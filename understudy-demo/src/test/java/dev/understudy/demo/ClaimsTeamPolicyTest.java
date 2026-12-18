package dev.understudy.demo;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ClaimsTeamPolicyTest {

  private final ClaimsTeamPolicy policy = new ClaimsTeamPolicy(false);
  private final ClaimsTeamPolicy driftedPolicy = new ClaimsTeamPolicy(true);

  @Nested
  class Investigate {

    @Test
    void claimsAboveTwentyThousand() {
      assertThat(policy.decide(claim(20_000.01, ClaimType.MOTOR, CustomerTier.STANDARD, 0, 60)))
          .isEqualTo(TriageDecision.INVESTIGATE);
    }

    @Test
    void notAtExactlyTwentyThousand() {
      assertThat(policy.decide(claim(20_000, ClaimType.MOTOR, CustomerTier.STANDARD, 0, 60)))
          .isEqualTo(TriageDecision.STANDARD);
    }

    @ParameterizedTest
    @CsvSource({"3", "4", "5"})
    void customersWithThreeOrMorePriorClaims(int priorClaims) {
      assertThat(policy.decide(claim(300, ClaimType.GLASS, CustomerTier.GOLD, priorClaims, 60)))
          .isEqualTo(TriageDecision.INVESTIGATE);
    }

    @Test
    void takesPrecedenceOverFastTrack() {
      assertThat(policy.decide(claim(25_000, ClaimType.GLASS, CustomerTier.GOLD, 0, 60)))
          .isEqualTo(TriageDecision.INVESTIGATE);
    }
  }

  @Nested
  class FastTrack {

    @Test
    void smallGlassClaims() {
      assertThat(policy.decide(claim(1_999.99, ClaimType.GLASS, CustomerTier.STANDARD, 2, 60)))
          .isEqualTo(TriageDecision.FAST_TRACK);
    }

    @Test
    void notGlassClaimsOfTwoThousandOrMore() {
      assertThat(policy.decide(claim(2_000, ClaimType.GLASS, CustomerTier.STANDARD, 0, 60)))
          .isEqualTo(TriageDecision.STANDARD);
    }

    @Test
    void goldCustomersBelowFiveThousand() {
      assertThat(policy.decide(claim(4_999.99, ClaimType.HOME, CustomerTier.GOLD, 0, 60)))
          .isEqualTo(TriageDecision.FAST_TRACK);
    }

    @Test
    void notGoldCustomersAtFiveThousandOrMore() {
      assertThat(policy.decide(claim(5_000, ClaimType.HOME, CustomerTier.GOLD, 0, 60)))
          .isEqualTo(TriageDecision.STANDARD);
    }

    @Test
    void notSilverCustomers() {
      assertThat(policy.decide(claim(1_000, ClaimType.TRAVEL, CustomerTier.SILVER, 0, 60)))
          .isEqualTo(TriageDecision.STANDARD);
    }
  }

  @Nested
  class Drift {

    @ParameterizedTest
    @CsvSource({"1", "2"})
    void investigatesYoungPolicies(int policyAgeMonths) {
      Claim claim = claim(500, ClaimType.GLASS, CustomerTier.STANDARD, 0, policyAgeMonths);

      assertThat(policy.decide(claim)).isEqualTo(TriageDecision.FAST_TRACK);
      assertThat(driftedPolicy.decide(claim)).isEqualTo(TriageDecision.INVESTIGATE);
    }

    @Test
    void leavesPoliciesOfThreeMonthsAndOlderUnchanged() {
      Claim claim = claim(500, ClaimType.GLASS, CustomerTier.STANDARD, 0, 3);

      assertThat(driftedPolicy.decide(claim)).isEqualTo(policy.decide(claim));
    }
  }

  static Claim claim(
      double amount, ClaimType type, CustomerTier tier, int priorClaims, int policyAgeMonths) {
    return new Claim("CLM-TEST-00001", amount, type, tier, priorClaims, policyAgeMonths);
  }
}
