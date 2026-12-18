package dev.understudy.demo;

import static java.util.Objects.requireNonNull;

import java.util.Arrays;
import java.util.List;
import java.util.random.RandomGenerator;

/**
 * A team of claims handlers who apply the {@link ClaimsTeamPolicy}, imperfectly.
 *
 * <p>Real people are inconsistent: with probability {@code noise} a handler picks one of the
 * other decisions at random. That noise is deliberate. It caps the agreement any model can reach
 * and gives Understudy's disagreement review something genuine to surface.
 *
 * <p>Not thread-safe: the underlying random generator is stateful.
 */
final class ClaimsTeam {

  private final List<String> handlers;
  private final ClaimsTeamPolicy policy;
  private final double noise;
  private final RandomGenerator random;

  /**
   * @param handlers user ids of the people in the team; must not be empty
   * @param policy the policy the team follows
   * @param noise probability (0-1) that a handler deviates from the policy
   * @param random source of randomness; pass a seeded generator for reproducible runs
   */
  ClaimsTeam(List<String> handlers, ClaimsTeamPolicy policy, double noise, RandomGenerator random) {
    if (handlers.isEmpty()) {
      throw new IllegalArgumentException("A claims team needs at least one handler");
    }
    if (noise < 0 || noise > 1) {
      throw new IllegalArgumentException("noise must be between 0 and 1: " + noise);
    }
    this.handlers = List.copyOf(handlers);
    this.policy = requireNonNull(policy, "policy");
    this.noise = noise;
    this.random = requireNonNull(random, "random");
  }

  /** Whether {@code userId} is one of the simulated handlers. */
  boolean isMember(String userId) {
    return handlers.contains(userId);
  }

  /** Picks a handler for the claim and lets them decide it. */
  Verdict triage(Claim claim) {
    String handler = handlers.get(random.nextInt(handlers.size()));
    TriageDecision prescribed = policy.decide(claim);
    if (random.nextDouble() >= noise) {
      return new Verdict(handler, prescribed, false);
    }
    List<TriageDecision> others =
        Arrays.stream(TriageDecision.values()).filter(d -> d != prescribed).toList();
    return new Verdict(handler, others.get(random.nextInt(others.size())), true);
  }

  /**
   * What one handler decided.
   *
   * @param handler user id of the handler who decided
   * @param decision the decision they submitted
   * @param deviated whether it differs from what the policy prescribes
   */
  record Verdict(String handler, TriageDecision decision, boolean deviated) {}
}
