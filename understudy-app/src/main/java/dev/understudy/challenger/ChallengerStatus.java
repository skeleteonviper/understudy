package dev.understudy.challenger;

/**
 * Lifecycle of a challenger. Only one non-retired challenger exists per task.
 *
 * <pre>
 *   SHADOW ──graduate──▶ GRADUATED ──drift / manual──▶ DEMOTED ──graduate──▶ GRADUATED
 *     │                                                   │
 *     └──────────── retrain (new version) ────────────────┴──▶ RETIRED
 * </pre>
 */
public enum ChallengerStatus {
  /** Predicts silently next to people; automates nothing. */
  SHADOW,
  /** Approved: generated processes may route confident cases to it. */
  GRADUATED,
  /** Pulled back: every case goes to people again, while it keeps predicting in shadow. */
  DEMOTED,
  /** Replaced by a newer version. */
  RETIRED
}
