package dev.understudy.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class ClaimGeneratorTest {

  private static final int SAMPLE = 20_000;
  private static final List<Claim> CLAIMS = generate(42, SAMPLE);

  @Test
  void sameSeedProducesTheSameClaims() {
    assertThat(generate(7, 100)).isEqualTo(generate(7, 100));
  }

  @Test
  void differentSeedsProduceDifferentClaims() {
    assertThat(generate(7, 100)).isNotEqualTo(generate(8, 100));
  }

  @Test
  void numbersClaimsWithThePrefix() {
    assertThat(generate(1, 3))
        .extracting(Claim::claimId)
        .containsExactly("CLM-TEST-00001", "CLM-TEST-00002", "CLM-TEST-00003");
  }

  @Test
  void claimTypesFollowTheirShares() {
    Map<ClaimType, Double> shares = shareBy(Claim::claimType);

    for (ClaimType type : ClaimType.values()) {
      assertThat(shares.get(type)).as(type.name()).isCloseTo(type.share(), within(0.02));
    }
  }

  @Test
  void customerTiersFollowTheirShares() {
    Map<CustomerTier, Double> shares = shareBy(Claim::customerTier);

    for (CustomerTier tier : CustomerTier.values()) {
      assertThat(shares.get(tier)).as(tier.name()).isCloseTo(tier.share(), within(0.02));
    }
  }

  @Test
  void priorClaimsAreBetweenZeroAndFiveAndSkewedLow() {
    Map<Integer, Double> shares = shareBy(Claim::priorClaims);

    assertThat(shares.keySet()).containsExactlyInAnyOrder(0, 1, 2, 3, 4, 5);
    for (int prior = 1; prior <= 5; prior++) {
      assertThat(shares.get(prior)).as("prior claims " + prior).isLessThan(shares.get(prior - 1));
    }
  }

  @Test
  void policyAgesCoverOneToOneHundredTwentyMonths() {
    assertThat(CLAIMS).extracting(Claim::policyAgeMonths).allMatch(age -> age >= 1 && age <= 120);
    assertThat(CLAIMS.stream().mapToInt(Claim::policyAgeMonths).summaryStatistics())
        .satisfies(
            stats -> {
              assertThat(stats.getMin()).isEqualTo(1);
              assertThat(stats.getMax()).isEqualTo(120);
            });
  }

  @Test
  void amountsAreMostlyModestWithARareLongTail() {
    assertThat(CLAIMS)
        .extracting(Claim::claimAmount)
        .allMatch(
            amount ->
                amount >= ClaimGenerator.MIN_AMOUNT && amount <= ClaimGenerator.MAX_AMOUNT);
    assertThat(fraction(c -> c.claimAmount() >= 200 && c.claimAmount() <= 8_000))
        .isGreaterThan(0.8);
    assertThat(fraction(c -> c.claimAmount() > ClaimsTeamPolicy.INVESTIGATION_AMOUNT))
        .isBetween(0.005, 0.03);
  }

  @Test
  void amountsAreRoundedToCents() {
    assertThat(CLAIMS)
        .extracting(Claim::claimAmount)
        .allMatch(amount -> Math.abs(amount * 100 - Math.round(amount * 100)) < 1e-6);
  }

  @Test
  void theTeamPolicyProducesEveryDecision() {
    ClaimsTeamPolicy policy = new ClaimsTeamPolicy(false);
    Map<TriageDecision, Double> shares = shareBy(policy::decide);

    assertThat(shares.keySet()).containsExactlyInAnyOrder(TriageDecision.values());
    assertThat(shares.values()).allMatch(share -> share > 0.1);
  }

  private static List<Claim> generate(long seed, int count) {
    ClaimGenerator generator = new ClaimGenerator(new SplittableRandom(seed), "CLM-TEST");
    return Stream.generate(generator::next).limit(count).toList();
  }

  private static <K> Map<K, Double> shareBy(Function<Claim, K> key) {
    return CLAIMS.stream()
        .collect(
            Collectors.groupingBy(
                key,
                Collectors.collectingAndThen(Collectors.counting(), n -> (double) n / SAMPLE)));
  }

  private static double fraction(Predicate<Claim> condition) {
    return (double) CLAIMS.stream().filter(condition).count() / SAMPLE;
  }
}
