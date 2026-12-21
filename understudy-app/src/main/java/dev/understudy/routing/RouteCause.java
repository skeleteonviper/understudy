package dev.understudy.routing;

/**
 * Which safeguard decided where a case went, in the order {@link RoutingService} checks them. Only
 * {@link #CONFIDENT} automates a case; every other cause sends it to a person.
 */
public enum RouteCause {
  NO_CHALLENGER(Route.HUMAN),
  /** The process was generated from another challenger version than the current one. */
  STALE_PROCESS(Route.HUMAN),
  /** The challenger is demoted or retired: the kill switch. */
  NOT_GRADUATED(Route.HUMAN),
  NO_RESULT(Route.HUMAN),
  ABSTAINED(Route.HUMAN),
  LOW_CONFIDENCE(Route.HUMAN),
  /** Another language model reads the text than the one the evidence was gathered with. */
  READER_CHANGED(Route.HUMAN),
  /** The task is no longer configured, so nothing says what is reserved for people and nobody checks it. */
  NO_POLICY(Route.HUMAN),
  /** The policy learns from another date on than the challenger did. */
  LEARNING_RESTARTED(Route.HUMAN),
  /** The policy's decision is made of other variables than the challenger learned to set. */
  OUTCOMES_CHANGED(Route.HUMAN),
  /** The policy's inputs, outcome, limits or when-missing are others than the ones the challenger was trained with. */
  POLICY_CHANGED(Route.HUMAN),
  /** Another process model was deployed than the approved one, and nobody has confirmed it yet. */
  PROCESS_CHANGED(Route.HUMAN),
  /** The single rule has too little evidence, lost it, or takes a decision reserved for people. */
  RULE_NOT_ALLOWED(Route.HUMAN),
  /** The result is not what the challenger decides for this case: the deployed table is not the generated one. */
  RESULT_CHANGED(Route.HUMAN),
  AUDIT_SAMPLE(Route.HUMAN),
  CONFIDENT(Route.AUTO);

  private final Route route;

  RouteCause(Route route) {
    this.route = route;
  }

  public Route route() {
    return route;
  }
}
