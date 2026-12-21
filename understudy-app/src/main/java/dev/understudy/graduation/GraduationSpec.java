package dev.understudy.graduation;

import dev.understudy.domain.TaskRef;
import java.util.List;
import java.util.Objects;

/**
 * Everything the BPMN rewrite needs to know about one graduation. Kept separate from the challenger
 * so the rewrite depends on names and numbers only, not on how they were learned.
 *
 * @param task the user task being graduated
 * @param decisionId the DMN decision the generated child process calls
 * @param outcomeVariables the variables the person's decision is written to; the automated decision
 *     is written to the same ones, so the rest of the process cannot tell the two apart
 * @param challengerVersion the challenger version the DMN was generated from, recorded as a task
 *     header so every routed case can be traced back to it
 * @param routeJobType the job type of Understudy's route worker
 * @param readJobType the job type of the step that reads free text before the decision, or null for no such step
 */
public record GraduationSpec(
    TaskRef task,
    String decisionId,
    List<String> outcomeVariables,
    int challengerVersion,
    String routeJobType,
    String readJobType) {

  private static final String CHILD_PROCESS_PREFIX = "understudy_process_";

  public GraduationSpec {
    Objects.requireNonNull(task, "task");
    requireText(decisionId, "decisionId");
    outcomeVariables = List.copyOf(outcomeVariables);
    if (outcomeVariables.isEmpty()) {
      throw new IllegalArgumentException("outcomeVariables must not be empty");
    }
    outcomeVariables.forEach(name -> requireText(name, "outcomeVariable"));
    requireText(routeJobType, "routeJobType");
    if (challengerVersion < 1) {
      throw new IllegalArgumentException("challengerVersion must be positive, got " + challengerVersion);
    }
  }

  /** The BPMN process id of the generated child process for a task. */
  public static String childProcessId(TaskRef task) {
    return CHILD_PROCESS_PREFIX + task.slug();
  }

  /** The BPMN process id of the generated child process. */
  public String childProcessId() {
    return childProcessId(task);
  }

  private static void requireText(String value, String name) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException(name + " must not be blank");
    }
  }
}
