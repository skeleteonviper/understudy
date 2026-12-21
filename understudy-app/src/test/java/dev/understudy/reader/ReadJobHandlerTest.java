package dev.understudy.reader;

import static dev.understudy.support.Fixtures.TASK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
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
import org.junit.jupiter.api.Test;

class ReadJobHandlerTest {

  private final TextReader reader = mock(TextReader.class);
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final ReadJobHandler handler =
      new ReadJobHandler(reader, Fixtures.readingProperties("http://localhost"), Fixtures.metrics(registry));
  private final JobClient client = mock(JobClient.class);
  private final ActivatedJob job = mock(ActivatedJob.class);

  @Test
  void answersOnlyTheProcessGeneratedForTheTask() throws Exception {
    when(job.getCustomHeaders()).thenReturn(Map.of(ProcessContract.HEADER_TASK, TASK.toString()));
    when(job.getBpmnProcessId()).thenReturn("copied-process");
    assertThatThrownBy(() -> handler.handle(client, job))
        .isInstanceOf(IllegalStateException.class).hasMessageContaining("only process '" + TASK.childProcessId() + "'");
    verifyNoInteractions(reader, client);
    assertThat(registry.get("understudy.foreign.jobs").tag("job", "read").counter().count()).isEqualTo(1);

    when(job.getBpmnProcessId()).thenReturn(TASK.childProcessId());
    when(reader.read(any(), any())).thenReturn(Map.of("injury", "NO"));
    CompleteJobCommandStep1 complete = mock(CompleteJobCommandStep1.class);
    when(client.newCompleteCommand(job)).thenReturn(complete);
    when(complete.variables(Map.<String, Object>of("injury", "NO"))).thenReturn(complete);
    when(complete.send()).thenReturn(mock(CamundaFuture.class));
    handler.handle(client, job);
    verify(complete).send();
  }
}
