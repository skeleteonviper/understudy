package dev.understudy.bank.branch;

import dev.understudy.bank.LoanApplication;
import dev.understudy.bank.UnderwritingDecision.Decision;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * One line of the HMDA register: an application, what the lender decided and whether the customer took the loan.
 * Only the application itself is sent to the bank; the rest stays here until an underwriter or customer is asked.
 */
record RecordedApplication(LoanApplication application, Decision decision, List<String> reasons, boolean accepted) {

  private static final Map<String, String> PURPOSES = Map.of("1", "PURCHASE", "2", "IMPROVEMENT", "31", "REFINANCING",
      "32", "CASH_OUT_REFINANCING", "4", "OTHER");
  private static final Map<String, String> OCCUPANCIES = Map.of("1", "HOME", "2", "SECOND_HOME", "3", "INVESTMENT");
  private static final List<String> REASONS = List.of("DEBT_TO_INCOME", "EMPLOYMENT_HISTORY", "CREDIT_HISTORY",
      "COLLATERAL", "INSUFFICIENT_CASH", "UNVERIFIABLE_INFORMATION", "INCOMPLETE", "MORTGAGE_INSURANCE_DENIED", "OTHER");
  /** The register hides the exact value outside 36 to 49 percent, so the middle of the published range is used. */
  private static final Map<String, Integer> DEBT_RANGES =
      Map.of("<20%", 15, "20%-<30%", 25, "30%-<36%", 33, "50%-60%", 55, ">60%", 65);

  static RecordedApplication of(String id, Map<String, String> line) {
    BigDecimal income = number(line.get("income"));
    LoanApplication application = new LoanApplication(
        id,
        number(line.get("loan_amount")),
        income,
        income == null, // the lender decided without it
        debtRatio(line.get("debt_to_income_ratio")),
        number(line.get("loan_to_value_ratio")),
        PURPOSES.getOrDefault(line.get("loan_purpose"), "OTHER"),
        OCCUPANCIES.getOrDefault(line.get("occupancy_type"), "OTHER"),
        "1".equals(line.get("lien_status")),
        "1".equals(line.get("open-end_line_of_credit")));
    String action = line.get("action_taken");
    return new RecordedApplication(application, "3".equals(action) ? Decision.DENY : Decision.APPROVE,
        reasons(line), "1".equals(action));
  }

  private static List<String> reasons(Map<String, String> line) {
    List<String> reasons = IntStream.rangeClosed(1, 4)
        .mapToObj(i -> line.getOrDefault("denial_reason-" + i, ""))
        .flatMap(code -> code.matches("[1-9]") ? Stream.of(REASONS.get(Integer.parseInt(code) - 1)) : Stream.empty())
        .distinct()
        .toList();
    return reasons.isEmpty() && "3".equals(line.get("action_taken")) ? List.of("OTHER") : reasons;
  }

  private static Integer debtRatio(String value) {
    Integer range = DEBT_RANGES.get(value);
    return range != null || !value.matches("\\d+") ? range : Integer.valueOf(value);
  }

  /** "NA" and "Exempt" mean that the lender did not have or did not have to report the value. */
  private static BigDecimal number(String value) {
    return value.matches("-?\\d+(\\.\\d+)?") ? new BigDecimal(value) : null;
  }
}
