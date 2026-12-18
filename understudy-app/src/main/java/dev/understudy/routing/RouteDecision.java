package dev.understudy.routing;

/**
 * Where one case went and why; persisted as the audit trail of every automated decision.
 *
 * @param cause the safeguard that decided the route
 * @param reason short human-readable explanation, e.g. "audit sample"
 * @param confidence the challenger's confidence, or null when it gave none
 */
public record RouteDecision(RouteCause cause, String reason, Double confidence) {

  public Route route() {
    return cause.route();
  }
}
