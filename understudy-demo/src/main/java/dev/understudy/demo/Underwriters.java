package dev.understudy.demo;

import io.camunda.client.CamundaClient;
import io.camunda.client.api.command.ClientException;
import io.camunda.client.api.search.enums.UserTaskState;
import io.camunda.client.api.search.response.UserTask;
import io.camunda.client.api.search.response.Variable;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

/**
 * Plays the underwriters: starts loan applications and reviews the AI's recommendations until no task has appeared for
 * {@link DemoProperties#idleTimeout()}. They confirm the AI where it is reliable and overrule it where the affordability
 * rules or an unclear risk speak against it. Now and then someone makes a mistake, as people do.
 */
final class Underwriters implements ApplicationRunner {

  static final String PROCESS_ID = "loan-application";
  static final String REVIEW_TASK = "review-recommendation";
  static final String SENIOR_TASK = "senior-decision";
  private static final Logger LOG = LoggerFactory.getLogger(Underwriters.class);

  private final CamundaClient client;
  private final DemoProperties properties;
  private final Retrier retrier;
  private final SplittableRandom random;

  Underwriters(CamundaClient client, DemoProperties properties) {
    this.client = client;
    this.properties = properties;
    this.retrier = new Retrier(properties.maxAttempts());
    this.random = new SplittableRandom(properties.seed());
  }

  @Override
  public void run(ApplicationArguments args) throws InterruptedException {
    deployOnce();
    String run = Long.toString(System.currentTimeMillis() / 1000, 36).toUpperCase(Locale.ROOT);
    for (int i = 1; i <= properties.claims(); i++) {
      LoanApplicant applicant = LoanApplicant.of("LOAN-%s-%d".formatted(run, i));
      retrier.call("Starting " + applicant.applicationId(), () -> client.newCreateInstanceCommand()
          .bpmnProcessId(PROCESS_ID).latestVersion().variables(applicant.toVariables()).send().join());
    }
    LOG.info("Started {} loan applications", properties.claims());
    int decided = workUntilIdle();
    LOG.info("Underwriters finished: {} tasks decided", decided);
  }

  /** A graduated process must stay the latest version, so an existing deployment is left as it is. */
  private void deployOnce() {
    if (client.newProcessDefinitionSearchRequest()
        .filter(filter -> filter.processDefinitionId(PROCESS_ID)).send().join().items().isEmpty()) {
      client.newDeployResourceCommand()
          .addResourceFromClasspath("bpmn/loan-application.bpmn")
          .addResourceFromClasspath("dmn/loan-affordability.dmn")
          .addResourceFromClasspath("forms/loan-review.form")
          .send()
          .join();
      LOG.info("Deployed process '{}' with its decision table and form", PROCESS_ID);
    }
  }

  private int workUntilIdle() throws InterruptedException {
    Set<Long> settled = new HashSet<>();
    long idleSince = System.nanoTime();
    while (System.nanoTime() - idleSince < properties.idleTimeout().toNanos()) {
      for (UserTask task : openTasks()) {
        // The search index lags a moment behind; never work a task twice, nor one a presenter has picked up.
        if (!settled.contains(task.getUserTaskKey()) && task.getAssignee() == null && work(task)) {
          settled.add(task.getUserTaskKey());
          idleSince = System.nanoTime();
        }
      }
      Thread.sleep(properties.pollInterval());
    }
    return settled.size();
  }

  /** Also finds the copies of the task in the process Understudy generates, which keep the element id. */
  private List<UserTask> openTasks() {
    return Stream.of(REVIEW_TASK, SENIOR_TASK).flatMap(element -> openTasks(element).stream()).toList();
  }

  private List<UserTask> openTasks(String element) {
    return retrier.call("Searching open tasks", () -> client.newUserTaskSearchRequest()
        .filter(filter -> filter.elementId(element).state(UserTaskState.CREATED))
        .sort(sort -> sort.creationDate().asc())
        .page(page -> page.limit(100))
        .send()
        .join()
        .items());
  }

  private boolean work(UserTask task) {
    Map<String, Object> seen = new HashMap<>();
    for (Variable variable : retrier.call("Reading task " + task.getUserTaskKey(), () -> client
        .newUserTaskEffectiveVariableSearchRequest(task.getUserTaskKey()).withFullValues().send().join().items())) {
      seen.put(variable.getName(), variable.getValueAsType(Object.class));
    }
    if (!seen.containsKey("aiRecommendation") || !seen.containsKey("affordability")) {
      return false; // not searchable yet; the next poll finds them
    }
    String decision = SENIOR_TASK.equals(task.getElementId())
        ? "COMFORTABLE".equals(seen.get("affordability")) ? "APPROVE" : "REJECT"
        : decide(seen);
    String person = properties.handlers().get(random.nextInt(properties.handlers().size()));
    try {
      retrier.call("Assigning", () -> client.newAssignUserTaskCommand(task.getUserTaskKey()).assignee(person).send().join());
      retrier.call("Deciding", () -> client.newCompleteUserTaskCommand(task.getUserTaskKey())
          .variables(Map.of("loanDecision", decision)).send().join());
    } catch (ClientException e) {
      LOG.warn("Giving up on task {}: {}", task.getUserTaskKey(), e.getMessage());
    }
    return true;
  }

  private String decide(Map<String, Object> seen) {
    String decision = policy(seen);
    if (random.nextDouble() < properties.noise()) {
      return "REFER".equals(decision) ? "APPROVE" : "REFER";
    }
    return decision;
  }

  /** What the team agrees on when nobody makes a mistake. */
  static String policy(Map<String, Object> seen) {
    Object recommendation = seen.get("aiRecommendation");
    Object affordability = seen.get("affordability");
    if (!"APPROVE".equals(recommendation)) {
      return recommendation.toString();
    }
    boolean convincing = "LOW".equals(seen.get("aiRisk"))
        ? !"TOO_HIGH".equals(affordability)
        : "COMFORTABLE".equals(affordability);
    return convincing ? "APPROVE" : "REFER";
  }
}
