package dev.understudy.demo;

import dev.understudy.demo.CreditAnalyst.Assessment;
import dev.understudy.demo.CreditAnalyst.Step;
import io.camunda.client.CamundaClient;
import io.camunda.client.api.command.CompleteAdHocSubProcessResultStep1;
import io.camunda.client.api.response.ActivatedJob;
import io.camunda.client.api.worker.JobClient;
import io.camunda.client.api.worker.JobHandler;
import io.camunda.client.api.worker.JobWorker;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The systems around the loan process: the AI agent that runs the ad-hoc sub-process, the tools it can use, and the
 * services before and after the decision.
 */
final class LoanWorkers implements AutoCloseable {

  private static final Logger LOG = LoggerFactory.getLogger(LoanWorkers.class);

  private final List<JobWorker> workers = new ArrayList<>();
  private final CreditAnalyst analyst;

  LoanWorkers(CamundaClient client, CreditAnalyst analyst) {
    this.analyst = analyst;
    open(client, "demo-ai-agent", this::agent);
    tool(client, "demo-credit-bureau", applicant ->
        Map.of("creditScore", applicant.creditScore(), "missedPayments", applicant.missedPayments()));
    tool(client, "demo-sanctions-screening", applicant -> Map.of("listed", applicant.sanctioned()));
    tool(client, "demo-bank-statements", applicant -> Map.of("verifiedIncome", applicant.verifiedIncome()));
    tool(client, "demo-loan-history", applicant -> Map.of("repaidLoans", applicant.repaidLoans()));
    open(client, "demo-identity-check", (jobs, job) -> jobs.newCompleteCommand(job).variable("identityVerified", true).send().join());
    open(client, "demo-notify", (jobs, job) -> jobs.newCompleteCommand(job).send().join());
  }

  /**
   * One turn of the agent. Camunda creates a job when the sub-process starts and again whenever a tool has finished;
   * the agent waits for every tool it asked for, then uses more tools or finishes.
   */
  private void agent(JobClient client, ActivatedJob job) {
    Map<String, Object> variables = job.getVariablesAsMap();
    List<String> requested = new ArrayList<>(list(variables.get("toolsRequested")));
    Map<String, Map<String, Object>> findings = new LinkedHashMap<>();
    for (Map<String, Object> result : maps(variables.get("toolResults"))) {
      findings.put((String) result.get("tool"), map(result.get("result")));
    }
    if (findings.size() < requested.size()) {
      client.newCompleteCommand(job).withResult(result -> result.forAdHocSubProcess()).send().join();
      return;
    }
    Step step = think(variables, findings);
    requested.addAll(step.tools());
    Map<String, Object> state = new HashMap<>();
    state.put("toolsRequested", requested);
    state.put("assessment", step.assessment());
    client.newCompleteCommand(job)
        .variables(state)
        .withResult(result -> {
          CompleteAdHocSubProcessResultStep1 next = result.forAdHocSubProcess();
          for (String tool : step.tools()) {
            Map<String, Object> call = new HashMap<>();
            call.put("toolCall", Map.of("name", tool));
            call.put("toolCallResult", null); // local to this tool call, so parallel calls keep their results apart
            next = next.activateElement(tool).variables(call);
          }
          return next.completionConditionFulfilled(step.assessment() != null);
        })
        .send()
        .join();
  }

  private Step think(Map<String, Object> variables, Map<String, Map<String, Object>> findings) {
    try {
      return analyst.next(variables, findings);
    } catch (RuntimeException e) {
      LOG.warn("The AI analyst failed, a person decides without it: {}", e.getMessage());
      return Step.finish(Assessment.UNAVAILABLE);
    }
  }

  private void tool(CamundaClient client, String type, Function<LoanApplicant, Map<String, Object>> lookup) {
    open(client, type, (jobs, job) -> jobs.newCompleteCommand(job)
        .variable("toolCallResult", lookup.apply(LoanApplicant.of((String) job.getVariable("applicationId"))))
        .send()
        .join());
  }

  private void open(CamundaClient client, String type, JobHandler handler) {
    workers.add(client.newWorker().jobType(type).handler(handler).name("understudy-demo").open());
  }

  @SuppressWarnings("unchecked")
  private static List<String> list(Object value) {
    return value == null ? List.of() : (List<String>) value;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> map(Object value) {
    return value == null ? Map.of() : (Map<String, Object>) value;
  }

  @SuppressWarnings("unchecked")
  private static List<Map<String, Object>> maps(Object value) {
    return value == null ? List.of() : (List<Map<String, Object>>) value;
  }

  @Override
  public void close() {
    workers.forEach(JobWorker::close);
  }
}
