package dev.understudy.demo;

import static java.util.Objects.requireNonNull;

import java.util.List;
import java.util.function.ToDoubleFunction;
import java.util.random.RandomGenerator;

/**
 * Produces a realistic stream of insurance claims.
 *
 * <p>The mix of claim types, customer tiers, prior claims and amounts follows simple published
 * shares rather than uniform noise, so the decisions the simulated team makes look like a real
 * team's: mostly routine, with a long tail of large or suspicious claims. A seeded {@link
 * RandomGenerator} makes every run reproducible.
 *
 * <p>Not thread-safe: the underlying random generator is stateful.
 */
final class ClaimGenerator {

  /** Relative likelihood of 0, 1, 2, ... prior claims: most customers rarely claim. */
  private static final List<Double> PRIOR_CLAIMS_SHARES =
      List.of(0.45, 0.25, 0.14, 0.08, 0.05, 0.03);

  static final double MIN_AMOUNT = 50;
  static final double MAX_AMOUNT = 40_000;
  static final int MAX_POLICY_AGE_MONTHS = 120;

  private final RandomGenerator random;
  private final String idPrefix;
  private int sequence;

  /**
   * @param random source of randomness; pass a seeded generator for reproducible claims
   * @param idPrefix prefix of every generated claim id, e.g. a run identifier
   */
  ClaimGenerator(RandomGenerator random, String idPrefix) {
    this.random = requireNonNull(random, "random");
    this.idPrefix = requireNonNull(idPrefix, "idPrefix");
  }

  /** Generates the next claim. */
  Claim next() {
    sequence++;
    ClaimType type = pick(List.of(ClaimType.values()), ClaimType::share);
    return new Claim(
        "%s-%05d".formatted(idPrefix, sequence),
        amountFor(type),
        type,
        pick(List.of(CustomerTier.values()), CustomerTier::share),
        pickIndex(PRIOR_CLAIMS_SHARES),
        1 + random.nextInt(MAX_POLICY_AGE_MONTHS));
  }

  private double amountFor(ClaimType type) {
    double amount =
        Math.exp(Math.log(type.medianAmount()) + type.amountSpread() * random.nextGaussian());
    double bounded = Math.clamp(amount, MIN_AMOUNT, MAX_AMOUNT);
    return Math.round(bounded * 100) / 100.0;
  }

  private <T> T pick(List<T> options, ToDoubleFunction<T> share) {
    return options.get(pickIndex(options.stream().map(share::applyAsDouble).toList()));
  }

  private int pickIndex(List<Double> shares) {
    double total = shares.stream().mapToDouble(Double::doubleValue).sum();
    double roll = random.nextDouble(total);
    for (int i = 0; i < shares.size() - 1; i++) {
      roll -= shares.get(i);
      if (roll < 0) {
        return i;
      }
    }
    return shares.size() - 1;
  }
}
