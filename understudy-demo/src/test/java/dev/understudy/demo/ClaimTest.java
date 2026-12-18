package dev.understudy.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ClaimTest {

  private static final Claim CLAIM =
      new Claim("CLM-TEST-00001", 1_234.56, ClaimType.HOME, CustomerTier.SILVER, 2, 18);

  @Test
  void exposesTheVariablesTheProcessAndFormUse() {
    assertThat(CLAIM.toVariables())
        .containsExactlyInAnyOrderEntriesOf(
            Map.of(
                "claimId", "CLM-TEST-00001",
                "claimAmount", 1_234.56,
                "claimType", "home",
                "customerTier", "silver",
                "priorClaims", 2,
                "policyAgeMonths", 18));
  }

  @Test
  void roundTripsThroughVariables() {
    assertThat(Claim.fromVariables(CLAIM.toVariables())).isEqualTo(CLAIM);
  }

  @Test
  void acceptsWholeNumbersForTheAmount() {
    Map<String, Object> variables = new HashMap<>(CLAIM.toVariables());
    variables.put("claimAmount", 900);

    assertThat(Claim.fromVariables(variables).claimAmount()).isEqualTo(900.0);
  }

  @Test
  void rejectsMissingOrMistypedVariables() {
    Map<String, Object> missing = new HashMap<>(CLAIM.toVariables());
    missing.remove("customerTier");
    Map<String, Object> mistyped = new HashMap<>(CLAIM.toVariables());
    mistyped.put("priorClaims", "two");

    assertThatIllegalArgumentException()
        .isThrownBy(() -> Claim.fromVariables(missing))
        .withMessageContaining("customerTier");
    assertThatIllegalArgumentException()
        .isThrownBy(() -> Claim.fromVariables(mistyped))
        .withMessageContaining("priorClaims");
  }

  @Test
  void rejectsUnknownCategories() {
    Map<String, Object> variables = new HashMap<>(CLAIM.toVariables());
    variables.put("claimType", "pet");

    assertThatIllegalArgumentException()
        .isThrownBy(() -> Claim.fromVariables(variables))
        .withMessageContaining("pet");
  }
}
