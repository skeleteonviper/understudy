package dev.understudy.reader;

import dev.understudy.config.UnderstudyProperties;
import dev.understudy.config.UnderstudyProperties.TaskPolicy;
import dev.understudy.domain.ProcessContract;
import dev.understudy.domain.TaskRef;
import dev.understudy.jobs.JobAnswer;
import dev.understudy.metrics.UnderstudyMetrics.ForeignJob;
import dev.understudy.metrics.UnderstudyMetrics;
import io.camunda.client.api.response.ActivatedJob;
import io.camunda.client.api.worker.JobClient;
import io.camunda.client.api.worker.JobHandler;
import java.util.HashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Handles the read step of generated processes: answers the policy's questions before the DMN decides. When the model
 * fails, the answers are set to null and the DMN abstains, so the case goes to a person instead of waiting. A job of
 * another process than the one generated for its task fails, so nobody else can use the model through Understudy.
 */
@Component
public class ReadJobHandler implements JobHandler {

  private static final Logger log = LoggerFactory.getLogger(ReadJobHandler.class);

  private final TextReader reader;
  private final UnderstudyProperties properties;
  private final UnderstudyMetrics metrics;

  public ReadJobHandler(TextReader reader, UnderstudyProperties properties, UnderstudyMetrics metrics) {
    this.reader = reader;
    this.properties = properties;
    this.metrics = metrics;
  }

  @Override
  public void handle(JobClient client, ActivatedJob job) {
    TaskRef task = TaskRef.parse(job.getCustomHeaders().getOrDefault(ProcessContract.HEADER_TASK, ""))
        .inTenant(job.getTenantId());
    if (!task.childProcessId().equals(job.getBpmnProcessId())) {
      metrics.foreignJob(ForeignJob.READ);
      throw new IllegalStateException("Read job of element '%s' in process '%s' names task '%s', but only process '%s' reads for it"
          .formatted(job.getElementId(), job.getBpmnProcessId(), task, task.childProcessId()));
    }
    Map<String, Reading> readings = properties.policy(task).map(TaskPolicy::readings).orElse(Map.of());
    Map<String, Object> answers = new HashMap<>();
    readings.keySet().forEach(name -> answers.put(name, null));
    try {
      answers.putAll(reader.read(readings, job.getVariablesAsMap()));
      metrics.read(task, true);
    } catch (ReaderException e) {
      log.warn("Reading the text of {} failed, a person decides: {}", task, e.getMessage());
      metrics.read(task, false);
    }
    JobAnswer.send(client, job, client.newCompleteCommand(job).variables(answers));
  }
}
