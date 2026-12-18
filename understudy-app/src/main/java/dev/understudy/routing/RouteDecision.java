package dev.understudy.routing;

/**
 * Where one case went and why; persisted as the audit trail of every automated decision.
 *
 * @param reason short human-readable explanation, e.g. "audit sample"
 * @param confidence the challenger's confidence, or null when it gave none
 */
public record RouteDecision(Route route, String reason, Double confidence) {

  static RouteDecision human(String reason, Double confidence) {
    return new RouteDecision(Route.HUMAN, reason, confidence);
  }
}
