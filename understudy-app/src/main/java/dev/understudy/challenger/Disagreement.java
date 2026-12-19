package dev.understudy.challenger;

import java.time.Instant;
import java.util.Map;

/**
 * A decided task where the challenger predicted something other than the person decided.
 *
 * @param review who a second person found right, or null while nobody reviewed it
 */
public record Disagreement(
    long userTaskKey,
    Map<String, Object> inputs,
    String humanDecision,
    String decidedBy,
    String predicted,
    double confidence,
    String ruleId,
    Instant decidedAt,
    Review review,
    String reviewedBy) {

  public Disagreement {
    inputs = Map.copyOf(inputs);
  }
}
