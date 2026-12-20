package dev.understudy.bank;

import io.camunda.client.annotation.JobWorker;
import io.camunda.client.api.response.ActivatedJob;
import io.camunda.client.exception.CamundaError;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** The automatic steps of the home loan process. */
@Component
public class BankWorkers {

  static final String ACCOUNT_CLOSED = "ACCOUNT_CLOSED";
  /** Nobody signed, so the decision table that Understudy generated took the decision. */
  static final String DECISION_TABLE = "decision-table";

  private static final Logger LOG = LoggerFactory.getLogger(BankWorkers.class);
  private static final Map<String, String> LETTERS = Map.of(
      "DOCUMENTS_MISSING", "We need your proof of income to go on with your application.",
      "CLOSED_INCOMPLETE", "We closed your application because we did not receive the documents we asked for.",
      "OFFER", "We are happy to offer you the loan you applied for. The offer is valid for 30 days.",
      "OFFER_WITHDRAWN", "You did not take up our offer, so we closed your application.",
      "PAYOUT_FAILED", "We could not pay out your loan because your account is closed. Nothing was charged.",
      "REFUSAL", "We cannot offer you this loan. Our reasons: ");

  private final BankRecords records;

  BankWorkers(BankRecords records) {
    this.records = records;
  }

  @JobWorker(type = "bank-check-application")
  public Map<String, Object> checkApplication(ActivatedJob job) {
    LoanApplication application = records.application(id(job));
    boolean incomeMissing = application.income() == null && !application.incomeWaived();
    records.status(application.id(), "IN_REVIEW");
    Map<String, Object> result = new HashMap<>();
    result.put("income", application.income());
    result.put("missingDocuments", incomeMissing ? List.of("PROOF_OF_INCOME") : List.of());
    return result;
  }

  @JobWorker(type = "bank-read-credit-file")
  public Map<String, Object> readCreditFile(ActivatedJob job) {
    Map<String, Object> result = new HashMap<>();
    result.put("debtRatio", records.application(id(job)).debtRatio());
    return result;
  }

  @JobWorker(type = "bank-assess-property")
  public Map<String, Object> assessProperty(ActivatedJob job) {
    Map<String, Object> result = new HashMap<>();
    result.put("loanToValue", records.application(id(job)).loanToValue());
    return result;
  }

  @JobWorker(type = "bank-send-letter")
  @Transactional
  public void sendLetter(ActivatedJob job) {
    write(job);
  }

  @JobWorker(type = "bank-close-application")
  @Transactional
  public void closeApplication(ActivatedJob job) {
    write(job);
  }

  /** The letter, the new status and, where there is one, the decision belong together. */
  private void write(ActivatedJob job) {
    String id = id(job);
    String letter = job.getCustomHeaders().get("letter");
    Map<String, Object> variables = job.getVariablesAsMap();
    List<String> reasons = reasons(variables);
    if (variables.get("underwritingDecision") instanceof String decision) {
      String underwriter = variables.get("underwriter") instanceof String name ? name : DECISION_TABLE;
      records.decision(id, decision, underwriter, reasons);
    }
    records.letter(id, letter, LETTERS.get(letter) + ("REFUSAL".equals(letter) ? String.join(", ", reasons) : ""));
    records.status(id, job.getCustomHeaders().get("status"));
  }

  @SuppressWarnings("unchecked")
  private static List<String> reasons(Map<String, Object> variables) {
    return variables.get("denialReasons") instanceof List<?> reasons ? (List<String>) reasons : List.of();
  }

  @JobWorker(type = "bank-remind-team-lead")
  public void remindTeamLead(ActivatedJob job) {
    LOG.warn("Application {} has waited a day for an underwriter", id(job));
  }

  @JobWorker(type = "bank-book-loan")
  public void bookLoan(ActivatedJob job) {
    records.book(id(job));
  }

  @JobWorker(type = "bank-reverse-booking")
  public void reverseBooking(ActivatedJob job) {
    records.reverseBooking(id(job));
  }

  @JobWorker(type = "bank-pay-out")
  @Transactional
  public void payOut(ActivatedJob job) {
    String id = id(job);
    if (records.accountClosed(id)) {
      throw CamundaError.bpmnError(ACCOUNT_CLOSED, "The account of application " + id + " is closed");
    }
    records.payOut(id);
    records.status(id, "PAID_OUT");
  }

  private static String id(ActivatedJob job) {
    return (String) job.getVariable("applicationId");
  }
}
