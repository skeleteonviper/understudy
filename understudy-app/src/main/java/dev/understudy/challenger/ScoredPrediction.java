package dev.understudy.challenger;

/**
 * One shadow prediction compared with the person's decision.
 *
 * @param predicted the challenger's decision, or null when it abstained
 * @param confidence the challenger's confidence; 0 for an abstention
 * @param outcome the person's decision
 */
public record ScoredPrediction(String predicted, double confidence, String outcome) {

  public boolean abstained() {
    return predicted == null;
  }

  /** Whether the challenger decided like the person; never true for an abstention. */
  public boolean agreed() {
    return outcome.equals(predicted);
  }
}
