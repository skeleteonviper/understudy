package dev.understudy.challenger;

import java.util.List;

/**
 * Whether a challenger has earned graduation, and if not, what is still missing.
 *
 * @param blockers human-readable reasons, e.g. "needs 12 more confident shadow decisions"
 */
public record Readiness(boolean ready, List<String> blockers) {

  public Readiness {
    blockers = List.copyOf(blockers);
  }

  /** Ready when nothing blocks graduation. */
  public static Readiness of(List<String> blockers) {
    return new Readiness(blockers.isEmpty(), blockers);
  }
}
