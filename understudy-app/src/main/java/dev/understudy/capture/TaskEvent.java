package dev.understudy.capture;

import dev.understudy.domain.TaskRef;
import java.time.Instant;
import java.util.Map;

/**
 * One user task lifecycle event, as delivered by the global user task listener.
 *
 * @param task which user task this is; taken from the {@code understudy-task} header when present
 *     (human fallback tasks in graduated processes), otherwise from the job's process and element
 * @param actor the assignee at the time of the event, i.e. who decided on completion
 * @param variables the variables the capture worker fetched (only allow-listed names)
 */
public record TaskEvent(
    Lifecycle lifecycle,
    TaskRef task,
    long userTaskKey,
    long processInstanceKey,
    String actor,
    Map<String, Object> variables,
    Instant occurredAt) {

  public TaskEvent {
    variables = Map.copyOf(variables);
  }

  TaskEvent withoutActor() {
    return new TaskEvent(lifecycle, task, userTaskKey, processInstanceKey, null, variables, occurredAt);
  }

  /** The listener events Understudy subscribes to. */
  public enum Lifecycle {
    CREATING,
    COMPLETING,
    CANCELING
  }
}
