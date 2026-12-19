package dev.understudy.demo;

import java.util.Map;

/**
 * Stands in for a language model, so the demo runs without one and every run is repeatable. It behaves like an agent:
 * it chooses tools depending on what the earlier ones returned. Set {@code demo.ai.url} to use a real model instead.
 */
final class ScriptedAnalyst implements CreditAnalyst {

  @Override
  public Step next(Map<String, Object> application, Map<String, Map<String, Object>> findings) {
    if (!findings.containsKey("credit-bureau")) {
      return Step.use("credit-bureau", "sanctions-screening");
    }
    if (Boolean.TRUE.equals(findings.get("sanctions-screening").get("listed"))) {
      return Step.finish(new Assessment("REJECT", "HIGH", 99, "The applicant is on a sanctions list.", true));
    }
    int score = number(findings.get("credit-bureau"), "creditScore");
    boolean needsProof = number(application, "amount") > 20_000 || "SELF_EMPLOYED".equals(application.get("employment"));
    if (needsProof && !findings.containsKey("bank-statements")) {
      return Step.use("bank-statements");
    }
    boolean inconclusive = score >= 580 && score < 680;
    if (inconclusive && !findings.containsKey("loan-history")) {
      return Step.use("loan-history");
    }
    if (score < 580) {
      return Step.finish(new Assessment(
          "REJECT", "HIGH", 92, "The credit score of %d points to a high risk of default.".formatted(score), false));
    }
    if (needsProof
        && number(findings.get("bank-statements"), "verifiedIncome") < number(application, "monthlyIncome") * 9 / 10) {
      return Step.finish(new Assessment(
          "REJECT", "HIGH", 88, "The bank statements show a much lower income than stated.", false));
    }
    if (!inconclusive) {
      return Step.finish(new Assessment(
          "APPROVE", "LOW", 95, "Credit score %d, no missed payments.".formatted(score), false));
    }
    int repaid = number(findings.get("loan-history"), "repaidLoans");
    return Step.finish(repaid > 0
        ? new Assessment("APPROVE", "MEDIUM", 74,
            "Average credit score of %d, but %d earlier loans were repaid.".formatted(score, repaid), false)
        : new Assessment("REFER", "MEDIUM", 58,
            "Average credit score of %d and no earlier loans to judge by.".formatted(score), false));
  }

  private static int number(Map<String, Object> values, String name) {
    return ((Number) values.get(name)).intValue();
  }
}
