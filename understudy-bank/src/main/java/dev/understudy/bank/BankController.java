package dev.understudy.bank;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Everything customers, branches and underwriters do. Any front end can sit on top; none is needed. */
@RestController
@RequestMapping("/api")
class BankController {

  record Documents(@NotNull @Positive BigDecimal income) {}

  record OfferAnswer(@NotNull Boolean accepted) {}

  private final BankRecords records;
  private final HomeLoanProcess process;

  BankController(BankRecords records, HomeLoanProcess process) {
    this.records = records;
    this.process = process;
  }

  /** Safe to repeat: an application that did not reach Camunda the first time does so now, others stay as they are. */
  @PostMapping("/applications")
  ResponseEntity<ApplicationState> apply(@Valid @RequestBody LoanApplication application) {
    boolean added = records.add(application);
    ApplicationState state = state(application.id());
    if ("RECEIVED".equals(state.status())) {
      process.start(records.application(application.id()));
    }
    return ResponseEntity.status(added ? HttpStatus.CREATED : HttpStatus.OK).body(state);
  }

  @GetMapping("/applications/{id}")
  ApplicationState state(@PathVariable String id) {
    return records.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
  }

  @PostMapping("/applications/{id}/documents")
  @ResponseStatus(HttpStatus.ACCEPTED)
  void documents(@PathVariable String id, @Valid @RequestBody Documents documents) {
    require(id, "WAITING_FOR_DOCUMENTS");
    records.income(id, documents.income());
    process.documentsReceived(id);
  }

  @PostMapping("/applications/{id}/offer-answer")
  @ResponseStatus(HttpStatus.ACCEPTED)
  void answerOffer(@PathVariable String id, @Valid @RequestBody OfferAnswer answer) {
    require(id, "OFFERED");
    process.offerAnswered(id, answer.accepted());
  }

  @DeleteMapping("/applications/{id}/account")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void closeAccount(@PathVariable String id) {
    state(id);
    records.closeAccount(id);
  }

  @GetMapping("/work")
  List<WorkItem> work() {
    return process.openWork();
  }

  @PostMapping("/work/{taskKey}/decision")
  @ResponseStatus(HttpStatus.ACCEPTED)
  void decide(@PathVariable long taskKey, @Valid @RequestBody UnderwritingDecision decision) {
    if (!process.decide(taskKey, decision)) {
      throw new ResponseStatusException(HttpStatus.CONFLICT, "This application no longer waits for a decision");
    }
  }

  @GetMapping("/books")
  Map<String, Object> books() {
    return records.books();
  }

  private void require(String id, String status) {
    if (!status.equals(state(id).status())) {
      throw new ResponseStatusException(HttpStatus.CONFLICT, "Application " + id + " is not " + status);
    }
  }
}
