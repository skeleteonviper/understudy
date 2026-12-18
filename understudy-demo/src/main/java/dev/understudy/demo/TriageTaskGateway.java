package dev.understudy.demo;

import static java.util.Objects.requireNonNull;

import io.camunda.client.CamundaClient;
import io.camunda.client.api.search.enums.UserTaskState;
import io.camunda.client.api.search.response.UserTask;
import io.camunda.client.api.search.response.Variable;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Everything the simulated claims team does in Camunda, in the team's own vocabulary.
 *
 * <p>Keeping the Camunda client calls here means the simulator reads as a story ("start a claim,
 * pick up a task, decide it") and every call gets the same transient-failure handling.
 */
final class TriageTaskGateway {

  static final String PROCESS_ID = "claim-triage";
  static final String TASK_ELEMENT_ID = "triage-claim";
  static final String DECISION_VARIABLE = "triageDecision";

  /** Tasks fetched per search; the team works through them oldest first. */
  private static final int BATCH_SIZE = 100;

  private static final Set<String> CLAIM_VARIABLES =
      Set.of(
          Claim.CLAIM_ID,
          Claim.CLAIM_AMOUNT,
          Claim.CLAIM_TYPE,
          Claim.CUSTOMER_TIER,
          Claim.PRIOR_CLAIMS,
          Claim.POLICY_AGE_MONTHS);

  private final CamundaClient client;
  private final Retrier retrier;

  TriageTaskGateway(CamundaClient client, Retrier retrier) {
    this.client = requireNonNull(client, "client");
    this.retrier = requireNonNull(retrier, "retrier");
  }

  /** Starts a {@code claim-triage} instance for the claim and returns its key. */
  long startClaim(Claim claim) {
    return retrier.call(
        "Starting claim " + claim.claimId(),
        () ->
            client
                .newCreateInstanceCommand()
                .bpmnProcessId(PROCESS_ID)
                .latestVersion()
                .variables(claim.toVariables())
                .send()
                .join()
                .getProcessInstanceKey());
  }

  /**
   * Open "Triage claim" tasks, oldest first.
   *
   * <p>Filters on the element id only, not the process: once Understudy graduates the task, the
   * human fallback copy of the task lives in a different process that reuses this element id,
   * and the team must keep working those too.
   */
  List<UserTask> openTriageTasks() {
    return retrier.call(
        "Searching open triage tasks",
        () ->
            client
                .newUserTaskSearchRequest()
                .filter(f -> f.elementId(TASK_ELEMENT_ID).state(UserTaskState.CREATED))
                .sort(s -> s.creationDate().asc())
                .page(p -> p.limit(BATCH_SIZE))
                .send()
                .join()
                .items());
  }

  /**
   * Reads the claim shown on a task, exactly as the handler would see it on the form.
   *
   * @return the claim, or empty while the task's variables are not yet searchable (the search
   *     index is eventually consistent, so a just-created task can briefly lack them)
   */
  Optional<Claim> readClaim(long userTaskKey) {
    List<Variable> variables =
        retrier.call(
            "Reading variables of task " + userTaskKey,
            () ->
                client
                    .newUserTaskEffectiveVariableSearchRequest(userTaskKey)
                    .withFullValues()
                    .send()
                    .join()
                    .items());
    Map<String, Object> values = new HashMap<>();
    for (Variable variable : variables) {
      if (CLAIM_VARIABLES.contains(variable.getName())) {
        values.put(variable.getName(), variable.getValueAsType(Object.class));
      }
    }
    return values.keySet().containsAll(CLAIM_VARIABLES)
        ? Optional.of(Claim.fromVariables(values))
        : Optional.empty();
  }

  /** Claims the task for a handler, as a person does in Tasklist before working on it. */
  void assign(long userTaskKey, String handler) {
    retrier.call(
        "Assigning task " + userTaskKey + " to " + handler,
        () -> client.newAssignUserTaskCommand(userTaskKey).assignee(handler).send().join());
  }

  /** Submits the handler's decision, completing the task. */
  void complete(long userTaskKey, TriageDecision decision) {
    retrier.call(
        "Completing task " + userTaskKey,
        () ->
            client
                .newCompleteUserTaskCommand(userTaskKey)
                .variables(Map.of(DECISION_VARIABLE, decision.name()))
                .send()
                .join());
  }
}
