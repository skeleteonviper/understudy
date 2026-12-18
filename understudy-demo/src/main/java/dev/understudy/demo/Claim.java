package dev.understudy.demo;

import static java.util.Objects.requireNonNull;

import java.util.Map;

/**
 * An insurance claim as the claims handler sees it on the triage form.
 *
 * <p>The record maps one-to-one onto the process variables of {@code claim-triage}, so the same
 * names are used by the BPMN, the form, the simulator and Understudy's learned decision.
 *
 * @param claimId business identifier shown to the handler
 * @param claimAmount amount claimed, rounded to cents
 * @param claimType kind of claim
 * @param customerTier loyalty tier of the policy holder
 * @param priorClaims number of earlier claims on the policy (0-5)
 * @param policyAgeMonths how long the policy has existed, in months (1-120)
 */
record Claim(
    String claimId,
    double claimAmount,
    ClaimType claimType,
    CustomerTier customerTier,
    int priorClaims,
    int policyAgeMonths) {

  static final String CLAIM_ID = "claimId";
  static final String CLAIM_AMOUNT = "claimAmount";
  static final String CLAIM_TYPE = "claimType";
  static final String CUSTOMER_TIER = "customerTier";
  static final String PRIOR_CLAIMS = "priorClaims";
  static final String POLICY_AGE_MONTHS = "policyAgeMonths";

  Claim {
    requireNonNull(claimId, "claimId");
    requireNonNull(claimType, "claimType");
    requireNonNull(customerTier, "customerTier");
    if (claimAmount <= 0) {
      throw new IllegalArgumentException("claimAmount must be positive: " + claimAmount);
    }
    if (priorClaims < 0) {
      throw new IllegalArgumentException("priorClaims must not be negative: " + priorClaims);
    }
    if (policyAgeMonths < 1) {
      throw new IllegalArgumentException("policyAgeMonths must be at least 1: " + policyAgeMonths);
    }
  }

  /** The process variables a new {@code claim-triage} instance starts with. */
  Map<String, Object> toVariables() {
    return Map.of(
        CLAIM_ID, claimId,
        CLAIM_AMOUNT, claimAmount,
        CLAIM_TYPE, claimType.variableValue(),
        CUSTOMER_TIER, customerTier.variableValue(),
        PRIOR_CLAIMS, priorClaims,
        POLICY_AGE_MONTHS, policyAgeMonths);
  }

  /**
   * Rebuilds a claim from the variables a user task exposes.
   *
   * @param variables variable values already deserialized from JSON (numbers as {@link Number})
   * @throws IllegalArgumentException if a variable is missing or has an unexpected type
   */
  static Claim fromVariables(Map<String, ?> variables) {
    return new Claim(
        require(variables, CLAIM_ID, String.class),
        require(variables, CLAIM_AMOUNT, Number.class).doubleValue(),
        ClaimType.fromVariableValue(require(variables, CLAIM_TYPE, String.class)),
        CustomerTier.fromVariableValue(require(variables, CUSTOMER_TIER, String.class)),
        require(variables, PRIOR_CLAIMS, Number.class).intValue(),
        require(variables, POLICY_AGE_MONTHS, Number.class).intValue());
  }

  private static <T> T require(Map<String, ?> variables, String name, Class<T> type) {
    Object value = variables.get(name);
    if (!type.isInstance(value)) {
      throw new IllegalArgumentException(
          "Variable '%s' must be a %s but was: %s".formatted(name, type.getSimpleName(), value));
    }
    return type.cast(value);
  }
}
