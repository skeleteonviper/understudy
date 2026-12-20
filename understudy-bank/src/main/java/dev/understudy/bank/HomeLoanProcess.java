package dev.understudy.bank;

import io.camunda.client.CamundaClient;
import io.camunda.client.api.command.ProblemException;
import io.camunda.client.api.search.enums.UserTaskState;
import io.camunda.client.api.search.response.UserTask;
import io.camunda.client.api.search.response.Variable;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

/** The only place that talks to Camunda for the API: starts applications, passes on messages, lists and decides tasks. */
@Service
public class HomeLoanProcess {

  static final String PROCESS_ID = "home-loan";
  static final String UNDERWRITE_TASK = "underwrite-application";
  private static final Duration REMEMBER = Duration.ofDays(1);
  private static final int CONFLICT = 409;
  private static final int NOT_FOUND = 404;
  private static final Logger LOG = LoggerFactory.getLogger(HomeLoanProcess.class);

  private final CamundaClient client;

  HomeLoanProcess(CamundaClient client) {
    this.client = client;
  }

  /** The process Understudy graduated must stay the latest version, so an existing deployment is left as it is. */
  @EventListener(ApplicationReadyEvent.class)
  void deployOnce() {
    if (client.newProcessDefinitionSearchRequest()
        .filter(filter -> filter.processDefinitionId(PROCESS_ID)).send().join().items().isEmpty()) {
      client.newDeployResourceCommand()
          .addResourceFromClasspath("bpmn/home-loan.bpmn")
          .addResourceFromClasspath("dmn/home-loan-review-group.dmn")
          .addResourceFromClasspath("forms/home-loan-review.form")
          .send()
          .join();
      LOG.info("Deployed process '{}'", PROCESS_ID);
    }
  }

  void start(LoanApplication application) {
    Map<String, Object> variables = new HashMap<>();
    variables.put("applicationId", application.id());
    variables.put("amount", application.amount());
    variables.put("purpose", application.purpose());
    variables.put("occupancy", application.occupancy());
    variables.put("firstLien", application.firstLien());
    variables.put("creditLine", application.creditLine());
    publish("home-loan-application", application.id(), "received", variables);
  }

  void documentsReceived(String applicationId) {
    publish("home-loan-documents", applicationId, null, Map.of());
  }

  void offerAnswered(String applicationId, boolean accepted) {
    publish("home-loan-offer-answer", applicationId, "answered", Map.of("offerAccepted", accepted));
  }

  /** Camunda refuses a message id it knows, so a repeated call never starts or answers anything twice. */
  private void publish(String message, String applicationId, String messageId, Map<String, Object> variables) {
    var command = client.newPublishMessageCommand().messageName(message).correlationKey(applicationId)
        .timeToLive(REMEMBER).variables(variables);
    if (messageId != null) {
      command.messageId(applicationId + ":" + messageId);
    }
    try {
      command.send().join();
    } catch (ProblemException e) {
      if (e.code() != CONFLICT) {
        throw e;
      }
    }
  }

  /** Also finds the copy of the task in the process Understudy generates, which keeps the element id. */
  List<WorkItem> openWork() {
    return client.newUserTaskSearchRequest()
        .filter(filter -> filter.elementId(UNDERWRITE_TASK).state(UserTaskState.CREATED))
        .sort(sort -> sort.creationDate().asc())
        .page(page -> page.limit(100))
        .send()
        .join()
        .items()
        .stream()
        .map(this::workItem)
        .toList();
  }

  private WorkItem workItem(UserTask task) {
    Map<String, Object> facts = new HashMap<>();
    for (Variable variable : client.newUserTaskEffectiveVariableSearchRequest(task.getUserTaskKey())
        .withFullValues().send().join().items()) {
      if (WorkItem.FACTS.contains(variable.getName())) {
        facts.put(variable.getName(), variable.getValueAsType(Object.class));
      }
    }
    return new WorkItem(task.getUserTaskKey(), (String) facts.remove("applicationId"), task.getCandidateGroups(),
        task.getCreationDate(), facts);
  }

  /** @return false when the task is not an open underwriting task, for example because someone else was faster */
  boolean decide(long taskKey, UnderwritingDecision decision) {
    try {
      if (!UNDERWRITE_TASK.equals(client.newUserTaskGetRequest(taskKey).send().join().getElementId())) {
        return false;
      }
      client.newCompleteUserTaskCommand(taskKey)
          .variables(Map.of(
              "underwritingDecision", decision.decision().name(),
              "underwriter", decision.underwriter(),
              "denialReasons", decision.reasons()))
          .send()
          .join();
      return true;
    } catch (ProblemException e) {
      if (e.code() == CONFLICT || e.code() == NOT_FOUND) {
        LOG.info("Task {} cannot be decided now: {}", taskKey, e.details().getDetail());
        return false;
      }
      throw e;
    }
  }
}
