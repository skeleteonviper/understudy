package dev.understudy.demo;

import io.camunda.client.CamundaClient;
import io.camunda.client.api.command.ClientException;
import io.camunda.client.api.command.ProblemException;
import io.camunda.client.api.search.enums.UserTaskState;
import io.camunda.client.api.search.response.UserTask;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

/**
 * Connects the issue desk process to a public GitHub project. Past issues run through it in the order they were
 * opened; after that every new issue does, as soon as it is opened. A triage task is completed with the decision the
 * maintainers took on GitHub, once there is one. Until then anyone can claim the task in Tasklist and decide it.
 */
final class IssueDesk implements ApplicationRunner {

  static final String PROCESS_ID = "github-issue-desk";
  static final String TRIAGE_TASK = "triage-issue";
  private static final String MESSAGE = "github-issue";
  private static final Duration REMEMBER = Duration.ofDays(30);
  /** After graduation the decision table takes some issues, so not every issue leads to a task. */
  private static final Duration WAIT_FOR_TASK = Duration.ofMinutes(10);
  private static final int CONFLICT = 409;
  private static final Logger LOG = LoggerFactory.getLogger(IssueDesk.class);

  private final CamundaClient client;
  private final DemoProperties properties;
  private final DemoProperties.Issues settings;
  private final GitHubIssues github;
  private final Retrier retrier;

  private final Deque<GitHubIssue> past = new ArrayDeque<>();
  private final Map<Integer, String> decisions = new HashMap<>();
  private final Map<Integer, Instant> inProgress = new HashMap<>();
  private final Set<Long> settled = new HashSet<>();

  IssueDesk(CamundaClient client, DemoProperties properties) {
    this.client = client;
    this.properties = properties;
    this.settings = properties.issues();
    this.github = new GitHubIssues(settings.repository());
    this.retrier = new Retrier(properties.maxAttempts());
  }

  @Override
  public void run(ApplicationArguments args) throws IOException, InterruptedException {
    deployOnce();
    List<GitHubIssue> issues = github.openedSince(settings.since());
    remember(issues);
    issues.stream()
        .filter(issue -> issue.decision().isPresent())
        .sorted(Comparator.comparing(GitHubIssue::createdAt))
        .limit(properties.claims())
        .forEach(past::add);
    LOG.info("{} triaged issues of {} since {} to go through", past.size(), settings.repository(), settings.since());

    Instant nextLook = Instant.now();
    while (settings.live() || !past.isEmpty() || !inProgress.isEmpty()) {
      startPastIssues();
      if (settings.live() && !Instant.now().isBefore(nextLook)) {
        followGitHub();
        nextLook = Instant.now().plus(settings.lookEvery());
      }
      openTasks().forEach(this::decide);
      Thread.sleep(properties.pollInterval());
    }
    LOG.info("Issue desk finished: {} tasks decided", settled.size());
  }

  /** A graduated process must stay the latest version, so an existing deployment is left as it is. */
  private void deployOnce() {
    if (client.newProcessDefinitionSearchRequest()
        .filter(filter -> filter.processDefinitionId(PROCESS_ID)).send().join().items().isEmpty()) {
      client.newDeployResourceCommand()
          .addResourceFromClasspath("bpmn/github-issue-desk.bpmn")
          .addResourceFromClasspath("forms/issue-triage.form")
          .send()
          .join();
      LOG.info("Deployed process '{}' with its form", PROCESS_ID);
    }
  }

  /** A few at a time, so that the AI agent is not flooded and Understudy sees the issues in their real order. */
  private void startPastIssues() {
    inProgress.values().removeIf(started -> started.plus(WAIT_FOR_TASK).isBefore(Instant.now()));
    while (!past.isEmpty() && inProgress.size() < settings.parallel()) {
      GitHubIssue issue = past.poll();
      if (start(issue)) {
        inProgress.put(issue.number(), Instant.now());
      }
    }
  }

  private void followGitHub() throws InterruptedException {
    try {
      List<GitHubIssue> changed = github.recentlyChanged();
      remember(changed);
      changed.stream()
          .filter(issue -> issue.waitsForTriage() && issue.createdAt().isAfter(settings.since()))
          .forEach(this::start);
    } catch (IOException e) {
      LOG.warn("GitHub cannot be read now, trying again later: {}", e.getMessage());
    }
  }

  private void remember(List<GitHubIssue> issues) {
    issues.forEach(issue -> issue.decision().ifPresent(decision -> decisions.put(issue.number(), decision)));
  }

  /** Camunda refuses a message id it knows, so an issue never starts twice, not even after a restart of the desk. */
  private boolean start(GitHubIssue issue) {
    try {
      client.newPublishMessageCommand()
          .messageName(MESSAGE)
          .correlationKey("")
          .messageId(settings.repository() + "#" + issue.number())
          .timeToLive(REMEMBER)
          .variables(issue.toVariables(settings.repository()))
          .send()
          .join();
      LOG.info("Issue {} started: {}", issue.number(), issue.title());
      return true;
    } catch (ProblemException e) {
      if (e.code() == CONFLICT) {
        return false;
      }
      throw e;
    }
  }

  /** Also finds the copy of the task in the process Understudy generates, which keeps the element id. */
  private List<UserTask> openTasks() {
    return retrier.call("Searching open tasks", () -> client.newUserTaskSearchRequest()
        .filter(filter -> filter.elementId(TRIAGE_TASK).state(UserTaskState.CREATED))
        .sort(sort -> sort.creationDate().desc())
        .page(page -> page.limit(100))
        .send()
        .join()
        .items());
  }

  private void decide(UserTask task) {
    if (settled.contains(task.getUserTaskKey()) || task.getAssignee() != null) {
      return; // done already, or a person is working on it
    }
    Integer number = issueOf(task);
    String decision = decisions.get(number);
    if (decision == null) {
      return; // not searchable yet, or the maintainers have not decided
    }
    try {
      client.newCompleteUserTaskCommand(task.getUserTaskKey())
          .variables(Map.of("triageDecision", decision)).send().join();
      LOG.info("Issue {}: the maintainers decided {}", number, decision);
      settled.add(task.getUserTaskKey());
      inProgress.remove(number);
    } catch (ClientException e) {
      LOG.warn("Issue {} could not be completed, trying again: {}", number, e.getMessage());
    }
  }

  private Integer issueOf(UserTask task) {
    return retrier.call("Reading task " + task.getUserTaskKey(), () -> client
            .newUserTaskEffectiveVariableSearchRequest(task.getUserTaskKey()).withFullValues().send().join().items())
        .stream()
        .filter(variable -> "issueNumber".equals(variable.getName()))
        .map(variable -> variable.getValueAsType(Integer.class))
        .findFirst()
        .orElse(null);
  }
}
