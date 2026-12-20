package dev.understudy.bank;

import java.util.Set;

/** Where an application stands, and once there is a decision, who took it. */
public record ApplicationState(String id, String status, String decision, String decidedBy, String denialReasons) {

  private static final Set<String> FINAL =
      Set.of("CLOSED_INCOMPLETE", "REFUSED", "NOT_ACCEPTED", "PAID_OUT", "PAYOUT_FAILED");

  public boolean finished() {
    return FINAL.contains(status);
  }
}
