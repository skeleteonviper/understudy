package dev.understudy.capture;

import dev.understudy.capture.TaskEvent.Lifecycle;
import dev.understudy.domain.ProcessContract;
import dev.understudy.domain.TaskRef;
import dev.understudy.jobs.JobAnswer;
import dev.understudy.metrics.UnderstudyMetrics.ForeignJob;
import dev.understudy.metrics.UnderstudyMetrics;
import io.camunda.client.api.response.ActivatedJob;
import io.camunda.client.api.response.UserTaskProperties;
import io.camunda.client.api.search.enums.JobKind;
import io.camunda.client.api.search.enums.ListenerEventType;
import io.camunda.client.api.worker.JobClient;
import io.camunda.client.api.worker.JobHandler;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Handles the jobs of Understudy's global user task listener.
 *
 * <p>The engine holds the user task until this job completes, so observing must never get in the
 * way of people's work: recording is local and quick, and any failure is logged and swallowed
 * (fail-open) before the job is completed. Listener jobs are completed without variables, because
 * Understudy only watches and the engine rejects variables from task listeners.
 */
@Component
public class CaptureJobHandler implements JobHandler {

  private static final Logger log = LoggerFactory.getLogger(CaptureJobHandler.class);

  private final CaptureService capture;
  private final UnderstudyMetrics metrics;

  public CaptureJobHandler(CaptureService capture, UnderstudyMetrics metrics) {
    this.capture = capture;
    this.metrics = metrics;
  }

  /**
   * @throws IllegalStateException for a job that is not a user task listener job: the job type is
   *     used somewhere it does not belong, which should surface as an incident, not be ignored
   */
  @Override
  public void handle(JobClient client, ActivatedJob job) {
    if (job.getKind() != JobKind.TASK_LISTENER) {
      throw new IllegalStateException(
          "Job type '%s' is reserved for Understudy's global user task listener, but job %d of element '%s' in process '%s' is a %s job"
              .formatted(job.getType(), job.getKey(), job.getElementId(), job.getBpmnProcessId(), job.getKind()));
    }
    try {
      lifecycle(job.getListenerEventType()).ifPresentOrElse(
          lifecycle -> record(toEvent(lifecycle, job)),
          () -> log.debug("Ignoring {} event of user task {}", job.getListenerEventType(), userTaskKey(job)));
    } catch (RuntimeException e) {
      metrics.captureFailed(job.getListenerEventType());
      log.error("Could not record the {} event of user task {} (job {}); the task continues unobserved",
          job.getListenerEventType(), userTaskKey(job), job.getKey(), e);
    }
    JobAnswer.send(client, job, client.newCompleteCommand(job));
  }

  private void record(TaskEvent event) {
    capture.record(event);
    metrics.captured(event.task(), event.lifecycle());
  }

  private static Optional<Lifecycle> lifecycle(ListenerEventType type) {
    return switch (type) {
      case CREATING -> Optional.of(Lifecycle.CREATING);
      case COMPLETING -> Optional.of(Lifecycle.COMPLETING);
      case CANCELING -> Optional.of(Lifecycle.CANCELING);
      case null, default -> Optional.empty();
    };
  }

  private TaskEvent toEvent(Lifecycle lifecycle, ActivatedJob job) {
    Long userTaskKey = userTaskKey(job);
    if (userTaskKey == null) {
      throw new IllegalStateException("Task listener job " + job.getKey() + " carries no user task key");
    }
    return new TaskEvent(
        lifecycle,
        taskRef(job),
        userTaskKey,
        job.getProcessInstanceKey(),
        job.getUserTask().getAssignee(),
        setVariables(job.getVariablesAsMap()),
        Instant.now());
  }

  /**
   * Human fallback tasks in graduated processes carry the original task in a header, so their
   * decisions keep counting for the task they stand in for. The header counts only in the process
   * generated for that very task: any other process that has it, say a copy, would feed evidence to a
   * task it has nothing to do with, so there it is just another user task.
   */
  private TaskRef taskRef(ActivatedJob job) {
    TaskRef own = new TaskRef(job.getBpmnProcessId(), job.getElementId(), job.getTenantId());
    String header = job.getCustomHeaders().get(ProcessContract.HEADER_TASK);
    if (header == null) {
      return own;
    }
    Optional<TaskRef> claimed = claimed(header, job.getTenantId());
    if (claimed.filter(task -> task.childProcessId().equals(job.getBpmnProcessId())).isPresent()) {
      return claimed.get();
    }
    metrics.foreignJob(ForeignJob.CAPTURE);
    log.warn("User task '{}' of process '{}' claims to be '{}', but Understudy did not generate that process for it; "
        + "it is recorded as a task of its own", job.getElementId(), job.getBpmnProcessId(), header);
    return own;
  }

  private static Optional<TaskRef> claimed(String header, String tenant) {
    try {
      return Optional.of(TaskRef.parse(header).inTenant(tenant));
    } catch (IllegalArgumentException invalid) {
      return Optional.empty();
    }
  }

  /** A variable set to null carries no information to learn from, so it counts as absent. */
  private static Map<String, Object> setVariables(Map<String, Object> variables) {
    Map<String, Object> set = new HashMap<>(variables);
    set.values().removeIf(Objects::isNull);
    return set;
  }

  private static Long userTaskKey(ActivatedJob job) {
    UserTaskProperties userTask = job.getUserTask();
    return userTask == null ? null : userTask.getUserTaskKey();
  }
}
