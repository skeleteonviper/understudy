package dev.understudy.demo;

import java.util.Map;
import java.util.SplittableRandom;

/**
 * A simulated loan applicant. Everything follows from the application id, so the simulated credit bureau and the other
 * systems can look an applicant up again without a database.
 */
record LoanApplicant(
    String applicationId,
    int amount,
    int termMonths,
    int monthlyIncome,
    int monthlyDebt,
    String employment,
    String purpose,
    int creditScore,
    int missedPayments,
    int verifiedIncome,
    int repaidLoans,
    boolean sanctioned) {

  private static final String[] PURPOSES = {
    "We want to replace our old heating before the winter. The installer's quote is attached.",
    "I need a newer car to get to work, the old one failed its inspection last week.",
    "I would like to combine two smaller loans into one with a single monthly payment.",
    "We are expecting our second child and want to convert the attic into a bedroom.",
    "My bakery needs a second oven. Orders have doubled since spring and we turn customers away."
  };

  static LoanApplicant of(String applicationId) {
    SplittableRandom random = new SplittableRandom(applicationId.hashCode());
    int income = 1_800 + random.nextInt(60) * 100;
    int score = Math.clamp((int) random.nextGaussian(690, 70), 300, 850);
    return new LoanApplicant(
        applicationId,
        2_000 + random.nextInt(77) * 500,
        12 * (2 + random.nextInt(6)),
        income,
        random.nextInt(10) * 100,
        random.nextInt(4) == 0 ? "SELF_EMPLOYED" : "EMPLOYED",
        PURPOSES[random.nextInt(PURPOSES.length)],
        score,
        score >= 680 ? 0 : 1 + random.nextInt(4),
        random.nextInt(12) == 0 ? income * 6 / 10 : income,
        random.nextInt(3),
        random.nextInt(50) == 0);
  }

  /** What the customer fills in. The rest has to be found out. */
  Map<String, Object> toVariables() {
    return Map.of(
        "applicationId", applicationId,
        "amount", amount,
        "termMonths", termMonths,
        "monthlyIncome", monthlyIncome,
        "monthlyDebt", monthlyDebt,
        "employment", employment,
        "purpose", purpose);
  }
}
