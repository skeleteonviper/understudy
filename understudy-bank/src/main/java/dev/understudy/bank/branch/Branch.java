package dev.understudy.bank.branch;

import dev.understudy.bank.ApplicationState;
import dev.understudy.bank.UnderwritingDecision;
import dev.understudy.bank.WorkItem;
import dev.understudy.bank.UnderwritingDecision.Decision;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

/**
 * The people around the bank: customers who apply and answer offers, and underwriters who decide as the lender did.
 * It only uses the bank's API. What the lender decided never leaves this class before an underwriter is asked.
 */
@Service
class Branch {

  private static final Duration PATIENCE = Duration.ofMinutes(5);
  private static final Duration PAUSE = Duration.ofMillis(300);
  private static final String UNDERWRITER = "lender";

  /**
   * @param lender what the real lender decided
   * @param decision what was decided here
   * @param decidedBy the underwriter, or the decision table Understudy generated
   */
  record Result(String id, BigDecimal amount, Integer debtRatio, BigDecimal loanToValue, Decision lender,
      String decision, String decidedBy, String status) {}

  private final HmdaRegister register;
  private final RestClient bank;
  private List<RecordedApplication> waiting;

  Branch(HmdaRegister register, BranchProperties properties) {
    this.register = register;
    this.bank = RestClient.create(properties.bank() + "/api");
  }

  /** Sends the next applications and stays with them until each one is finished. One batch at a time. */
  synchronized List<Result> send(int size) throws IOException, InterruptedException {
    if (waiting == null) {
      waiting = new ArrayList<>(register.read());
    }
    Map<String, RecordedApplication> batch = new LinkedHashMap<>();
    while (batch.size() < size && !waiting.isEmpty()) {
      RecordedApplication next = waiting.removeFirst();
      ApplicationState state = bank.post().uri("/applications").body(next.application()).retrieve()
          .body(ApplicationState.class);
      if (!state.finished()) { // finished ones were sent before the last restart
        batch.put(next.application().id(), next);
      }
    }
    return accompany(batch);
  }

  private List<Result> accompany(Map<String, RecordedApplication> batch) throws InterruptedException {
    Map<String, Result> results = new LinkedHashMap<>();
    Set<Long> decided = new HashSet<>();
    Set<String> answered = new HashSet<>();
    Instant deadline = Instant.now().plus(PATIENCE);
    while (results.size() < batch.size()) {
      if (Instant.now().isAfter(deadline)) {
        throw new IllegalStateException("Not finished in time: "
            + batch.keySet().stream().filter(id -> !results.containsKey(id)).toList());
      }
      for (WorkItem item : bank.get().uri("/work").retrieve().body(WorkItem[].class)) {
        RecordedApplication recorded = batch.get(item.applicationId());
        if (recorded != null && !decided.contains(item.taskKey()) && decide(item, recorded)) {
          decided.add(item.taskKey());
        }
      }
      for (RecordedApplication recorded : batch.values()) {
        String id = recorded.application().id();
        if (results.containsKey(id)) {
          continue;
        }
        ApplicationState state = bank.get().uri("/applications/{id}", id).retrieve().body(ApplicationState.class);
        if ("OFFERED".equals(state.status()) && answered.add(id)) {
          // A customer the lender refused would have taken an offer.
          boolean accepted = recorded.accepted() || recorded.decision() == Decision.DENY;
          bank.post().uri("/applications/{id}/offer-answer", id).body(Map.of("accepted", accepted)).retrieve()
              .toBodilessEntity();
        } else if (state.finished()) {
          results.put(id, new Result(id, recorded.application().amount(), recorded.application().debtRatio(),
              recorded.application().loanToValue(), recorded.decision(), state.decision(), state.decidedBy(),
              state.status()));
        }
      }
      Thread.sleep(PAUSE);
    }
    return List.copyOf(results.values());
  }

  /** @return false when the bank refuses; if the application still waits, it is tried again */
  private boolean decide(WorkItem item, RecordedApplication recorded) {
    try {
      bank.post().uri("/work/{key}/decision", item.taskKey())
          .body(new UnderwritingDecision(recorded.decision(), UNDERWRITER, recorded.reasons()))
          .retrieve()
          .toBodilessEntity();
      return true;
    } catch (HttpClientErrorException e) {
      if (e.getStatusCode() != HttpStatus.CONFLICT) {
        throw e;
      }
      return false;
    }
  }
}
