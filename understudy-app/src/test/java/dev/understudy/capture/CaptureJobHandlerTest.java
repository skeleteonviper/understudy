package dev.understudy.capture;

import static dev.understudy.support.Fixtures.TASK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.understudy.capture.TaskEvent.Lifecycle;
import dev.understudy.domain.ProcessContract;
import dev.understudy.domain.TaskRef;
import dev.understudy.jobs.JobAnswer;
import dev.understudy.support.Fixtures;
import io.camunda.client.api.CamundaFuture;
import io.camunda.client.api.command.ClientException;
import io.camunda.client.api.command.CompleteJobCommandStep1;
import io.camunda.client.api.command.FailJobCommandStep1;
import io.camunda.client.api.command.ProblemException;
import io.camunda.client.api.command.FailJobCommandStep1.FailJobCommandStep2;
import io.camunda.client.api.response.ActivatedJob;
import io.camunda.client.api.response.UserTaskProperties;
import io.camunda.client.api.search.enums.JobKind;
import io.camunda.client.api.search.enums.ListenerEventType;
import io.camunda.client.api.worker.JobClient;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;
import org.mockito.ArgumentCaptor;

class CaptureJobHandlerTest {

  private final CaptureService capture = mock(CaptureService.class);
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final CaptureJobHandler handler = new CaptureJobHandler(capture, Fixtures.metrics(registry));
  private final JobClient client = mock(JobClient.class);
  private final CompleteJobCommandStep1 complete = mock(CompleteJobCommandStep1.class);
  private final ActivatedJob job = mock(ActivatedJob.class);

  @BeforeEach
  void listenerJob() {
    UserTaskProperties userTask = mock(UserTaskProperties.class);
    when(userTask.getUserTaskKey()).thenReturn(42L);
    when(userTask.getAssignee()).thenReturn("dana");
    Map<String, Object> variables = new HashMap<>();
    variables.put("claimAmount", 500);
    variables.put("claimType", null);

    when(job.getKind()).thenReturn(JobKind.TASK_LISTENER);
    when(job.getListenerEventType()).thenReturn(ListenerEventType.COMPLETING);
    when(job.getUserTask()).thenReturn(userTask);
    when(job.getBpmnProcessId()).thenReturn(TASK.processId());
    when(job.getElementId()).thenReturn(TASK.elementId());
    when(job.getProcessInstanceKey()).thenReturn(7L);
    when(job.getCustomHeaders()).thenReturn(Map.of());
    when(job.getVariablesAsMap()).thenReturn(variables);

    when(client.newCompleteCommand(job)).thenReturn(complete);
    when(complete.send()).thenReturn(mock(CamundaFuture.class));
  }

  @Test
  void recordsTheEventAndCompletesTheListenerJobWithoutVariables() {
    handler.handle(client, job);

    ArgumentCaptor<TaskEvent> event = ArgumentCaptor.forClass(TaskEvent.class);
    verify(capture).record(event.capture());
    assertThat(event.getValue()).satisfies(recorded -> {
      assertThat(recorded.lifecycle()).isEqualTo(Lifecycle.COMPLETING);
      assertThat(recorded.task()).isEqualTo(TASK);
      assertThat(recorded.userTaskKey()).isEqualTo(42L);
      assertThat(recorded.processInstanceKey()).isEqualTo(7L);
      assertThat(recorded.actor()).isEqualTo("dana");
      assertThat(recorded.variables()).containsExactly(Map.entry("claimAmount", 500));
    });
    assertThat(registry.get("understudy.capture.events")
        .tags("process", "claim-triage", "element", "triage-claim", "event", "completing").counter().count())
        .isEqualTo(1);
    assertCompletedWithoutVariables();
  }

  @Test
  void countsTasksWithoutAPolicyUnderOneSharedTagSoTheyAddNoSeries() {
    when(job.getBpmnProcessId()).thenReturn("onboarding");
    when(job.getElementId()).thenReturn("review-documents");

    handler.handle(client, job);

    assertThat(registry.get("understudy.capture.events")
        .tags("process", "unconfigured", "element", "unconfigured", "event", "completing").counter().count())
        .isEqualTo(1);
  }

  @Test
  void theTaskHeaderOfAGeneratedFallbackTaskTakesPrecedence() {
    when(job.getElementId()).thenReturn("triage-claim-human");
    when(job.getBpmnProcessId()).thenReturn(TASK.childProcessId());
    when(job.getCustomHeaders()).thenReturn(Map.of(ProcessContract.HEADER_TASK, TASK.toString()));

    handler.handle(client, job);

    ArgumentCaptor<TaskEvent> event = ArgumentCaptor.forClass(TaskEvent.class);
    verify(capture).record(event.capture());
    assertThat(event.getValue().task()).isEqualTo(TASK);
  }

  @Test
  void failsOpenWhenRecordingFails() {
    doThrow(new IllegalStateException("database down")).when(capture).record(any());

    handler.handle(client, job);

    assertThat(registry.get("understudy.capture.failures").tags("event", "completing").counter().count()).isEqualTo(1);
    assertThat(registry.find("understudy.capture.events").counters()).isEmpty();
    assertCompletedWithoutVariables();
  }

  @Test
  void aProcessThatOnlyClaimsToBeAnotherTaskIsRecordedAsItself() {
    when(job.getBpmnProcessId()).thenReturn("copied-process");
    when(job.getCustomHeaders()).thenReturn(Map.of(ProcessContract.HEADER_TASK, TASK.toString()));
    handler.handle(client, job);
    when(job.getCustomHeaders()).thenReturn(Map.of(ProcessContract.HEADER_TASK, "no-separator"));
    handler.handle(client, job);

    ArgumentCaptor<TaskEvent> event = ArgumentCaptor.forClass(TaskEvent.class);
    verify(capture, times(2)).record(event.capture());
    assertThat(event.getAllValues()).extracting(TaskEvent::task)
        .containsOnly(new TaskRef("copied-process", TASK.elementId()));
    assertThat(registry.get("understudy.foreign.jobs").tag("job", "capture").counter().count()).isEqualTo(2);
  }

  @Test
  void completesEventsItDoesNotObserveWithoutRecordingThem() {
    when(job.getListenerEventType()).thenReturn(ListenerEventType.ASSIGNING);

    handler.handle(client, job);

    verifyNoInteractions(capture);
    assertCompletedWithoutVariables();
  }

  @Test
  void rejectsJobsThatAreNotUserTaskListenerJobs() {
    when(job.getKind()).thenReturn(JobKind.BPMN_ELEMENT);
    when(job.getType()).thenReturn("understudy-capture");

    assertThatThrownBy(() -> handler.handle(client, job))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("reserved for Understudy's global user task listener")
        .hasMessageContaining("BPMN_ELEMENT");
    verifyNoInteractions(capture, client);
  }

  @Test
  void anAnswerTheBusyClusterRefusesIsTriedAgainWithoutUsingUpARetry() {
    when(complete.send()).thenThrow(new ClientException("timed out between gateway and broker"));
    when(job.getRetries()).thenReturn(3);
    FailJobCommandStep1 fail = mock(FailJobCommandStep1.class);
    FailJobCommandStep2 again = mock(FailJobCommandStep2.class, Answers.RETURNS_SELF);
    when(client.newFailCommand(job)).thenReturn(fail);
    when(fail.retries(3)).thenReturn(again);

    handler.handle(client, job);

    verify(again).retryBackoff(Duration.ofSeconds(1));
    verify(again).send();
  }

  @Test
  void anAnswerForAJobThatIsGoneIsDropped() {
    CompleteJobCommandStep1 complete = mock(CompleteJobCommandStep1.class);
    when(client.newCompleteCommand(job)).thenReturn(complete);
    ProblemException gone = mock(ProblemException.class);
    when(gone.code()).thenReturn(404);
    when(complete.send()).thenThrow(gone);

    JobAnswer.send(client, job, complete);

    verify(client, never()).newFailCommand(job);
  }

  @Test
  void anAnswerTheClusterRejectsForGoodUsesUpRetriesSoThatAnIncidentShowsIt() {
    CompleteJobCommandStep1 complete = mock(CompleteJobCommandStep1.class);
    ProblemException rejected = mock(ProblemException.class);
    when(rejected.code()).thenReturn(400);
    when(complete.send()).thenThrow(rejected);

    assertThatThrownBy(() -> JobAnswer.send(client, job, complete)).isSameAs(rejected);
  }

  private void assertCompletedWithoutVariables() {
    verify(complete).send();
    verify(complete, never()).variables(anyMap());
    verify(complete, never()).variable(anyString(), any());
  }
}
