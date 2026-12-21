package dev.understudy.routing;

import static dev.understudy.support.Fixtures.TASK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.understudy.domain.ProcessContract;
import dev.understudy.support.Fixtures;
import io.camunda.client.api.CamundaFuture;
import io.camunda.client.api.command.CompleteJobCommandStep1;
import io.camunda.client.api.response.ActivatedJob;
import io.camunda.client.api.worker.JobClient;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RouteJobHandlerTest {

  private static final Map<String, Object> RESULT = Map.of("decision", "APPROVE", "confidence", 0.95, "rule", "R1");

  private static final Map<String, Object> VARIABLES = Map.of(ProcessContract.VARIABLE_RESULT, RESULT, "claimAmount", 240);

  private final RoutingService routing = mock(RoutingService.class);
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final RouteJobHandler handler = new RouteJobHandler(routing, Fixtures.metrics(registry));
  private final JobClient client = mock(JobClient.class);
  private final ActivatedJob job = mock(ActivatedJob.class);

  @BeforeEach
  void routeJob() {
    when(job.getProcessInstanceKey()).thenReturn(7L);
    when(job.getElementId()).thenReturn("understudy-route");
    when(job.getBpmnProcessId()).thenReturn(TASK.childProcessId());
    when(job.getVariablesAsMap()).thenReturn(VARIABLES);
    when(job.getKey()).thenReturn(70L);
    when(routing.routed(70L)).thenReturn(Optional.empty());
  }

  @Test
  void completesTheJobWithTheRoute() {
    headers(Map.of(ProcessContract.HEADER_TASK, TASK.toString(), ProcessContract.HEADER_CHALLENGER_VERSION, "3"));
    when(routing.route(TASK, 3, 7L, 70L, RESULT, VARIABLES)).thenReturn(new RouteDecision(RouteCause.CONFIDENT, "confident, rule R1", 0.95));
    CompleteJobCommandStep1 complete = mock(CompleteJobCommandStep1.class);
    when(client.newCompleteCommand(job)).thenReturn(complete);
    when(complete.variable(ProcessContract.VARIABLE_ROUTE, "auto")).thenReturn(complete);
    when(complete.send()).thenReturn(mock(CamundaFuture.class));

    handler.handle(client, job);

    verify(complete).send();
  }

  @Test
  void answersTheSameWhenAJobIsHandedOutAgain() {
    headers(Map.of(ProcessContract.HEADER_TASK, TASK.toString(), ProcessContract.HEADER_CHALLENGER_VERSION, "3"));
    when(routing.routed(70L)).thenReturn(Optional.of(Route.HUMAN));
    CompleteJobCommandStep1 complete = mock(CompleteJobCommandStep1.class);
    when(client.newCompleteCommand(job)).thenReturn(complete);
    when(complete.variable(ProcessContract.VARIABLE_ROUTE, "human")).thenReturn(complete);
    when(complete.send()).thenReturn(mock(CamundaFuture.class));

    handler.handle(client, job);

    verify(complete).send();
    verify(routing, never()).route(any(), anyInt(), anyLong(), anyLong(), any(), any());
  }

  @Test
  void failsWithAClearMessageWhenAHeaderIsMissingOrInvalid() {
    headers(Map.of(ProcessContract.HEADER_TASK, TASK.toString()));
    assertThatThrownBy(() -> handler.handle(client, job))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("has no 'understudy-challenger' task header");

    headers(Map.of(ProcessContract.HEADER_TASK, TASK.toString(), ProcessContract.HEADER_CHALLENGER_VERSION, "latest"));
    assertThatThrownBy(() -> handler.handle(client, job))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("invalid 'understudy-challenger' header 'latest'");

    verifyNoInteractions(routing, client);
  }

  @Test
  void refusesToRouteForAProcessThatWasNotGeneratedForTheTask() {
    headers(Map.of(ProcessContract.HEADER_TASK, TASK.toString(), ProcessContract.HEADER_CHALLENGER_VERSION, "3"));
    when(job.getBpmnProcessId()).thenReturn("copied-process");

    assertThatThrownBy(() -> handler.handle(client, job))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("only process 'understudy_process_claim_triage__triage_claim' decides for it");
    assertThat(registry.get("understudy.foreign.jobs").tag("job", "route").counter().count()).isEqualTo(1);
    verifyNoInteractions(routing, client);
  }

  private void headers(Map<String, String> headers) {
    when(job.getCustomHeaders()).thenReturn(headers);
  }
}
