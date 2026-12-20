package dev.understudy.bank;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** The bank's tables. Camunda may run a job twice, so everything here can safely be repeated. */
@Repository
public class BankRecords {

  private static final String LOANS = "LOANS";
  private static final String CLEARING = "PAYOUT_CLEARING";
  private static final String CUSTOMERS = "CUSTOMER_ACCOUNTS";

  private final JdbcClient jdbc;

  BankRecords(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** @return false when the bank already has an application with this id */
  @Transactional
  public boolean add(LoanApplication application) {
    if (find(application.id()).isPresent()) {
      return false;
    }
    jdbc.sql("""
        INSERT INTO application (id, amount, income, income_waived, debt_ratio, loan_to_value, purpose, occupancy,
                                 first_lien, credit_line, status)
        VALUES (:id, :amount, :income, :incomeWaived, :debtRatio, :loanToValue, :purpose, :occupancy,
                :firstLien, :creditLine, 'RECEIVED')""").paramSource(application).update();
    jdbc.sql("INSERT INTO account (application_id) VALUES (:id)").param("id", application.id()).update();
    return true;
  }

  public Optional<ApplicationState> find(String id) {
    return jdbc.sql("SELECT id, status, decision, decided_by, denial_reasons FROM application WHERE id = :id")
        .param("id", id).query(ApplicationState.class).optional();
  }

  public LoanApplication application(String id) {
    return jdbc.sql("""
        SELECT id, amount, income, income_waived, debt_ratio, loan_to_value, purpose, occupancy, first_lien, credit_line
        FROM application WHERE id = :id""").param("id", id).query(LoanApplication.class).single();
  }

  public void income(String id, BigDecimal income) {
    jdbc.sql("UPDATE application SET income = :income, updated_at = CURRENT_TIMESTAMP WHERE id = :id")
        .param("income", income).param("id", id).update();
  }

  public void status(String id, String status) {
    jdbc.sql("UPDATE application SET status = :status, updated_at = CURRENT_TIMESTAMP WHERE id = :id")
        .param("status", status).param("id", id).update();
  }

  public void decision(String id, String decision, String decidedBy, List<String> reasons) {
    jdbc.sql("UPDATE application SET decision = :decision, decided_by = :by, denial_reasons = :reasons WHERE id = :id")
        .param("decision", decision)
        .param("by", decidedBy)
        .param("reasons", reasons.isEmpty() ? null : String.join(",", reasons))
        .param("id", id)
        .update();
  }

  public void letter(String id, String letter, String body) {
    jdbc.sql("""
        INSERT INTO outbox (application_id, letter, body) SELECT :id, :letter, :body
        WHERE NOT EXISTS (SELECT 1 FROM outbox WHERE application_id = :id AND letter = :letter)""")
        .param("id", id).param("letter", letter).param("body", body).update();
  }

  public void book(String id) {
    move(id, "BOOKING", LOANS, CLEARING);
  }

  public void reverseBooking(String id) {
    move(id, "REVERSAL", CLEARING, LOANS);
  }

  public void payOut(String id) {
    move(id, "PAYOUT", CLEARING, CUSTOMERS);
  }

  private void move(String id, String entry, String debit, String credit) {
    jdbc.sql("""
        INSERT INTO ledger (application_id, entry, debit, credit, amount)
        SELECT id, :entry, :debit, :credit, amount FROM application
        WHERE id = :id AND NOT EXISTS (SELECT 1 FROM ledger WHERE application_id = :id AND entry = :entry)""")
        .param("entry", entry).param("debit", debit).param("credit", credit).param("id", id).update();
  }

  public boolean accountClosed(String id) {
    return jdbc.sql("SELECT closed FROM account WHERE application_id = :id")
        .param("id", id).query(Boolean.class).single();
  }

  public void closeAccount(String id) {
    jdbc.sql("UPDATE account SET closed = TRUE WHERE application_id = :id").param("id", id).update();
  }

  /** Applications by status, and the balance of every account. Clearing must be zero when no payout is on its way. */
  public Map<String, Object> books() {
    Map<String, Object> statuses = totals("SELECT status AS k, COUNT(*) AS v FROM application GROUP BY status");
    Map<String, Object> balances = totals("""
        SELECT k, SUM(v) AS v FROM (
          SELECT debit AS k, amount AS v FROM ledger UNION ALL SELECT credit, -amount FROM ledger) entries
        GROUP BY k""");
    return Map.of("applications", statuses, "balances", balances);
  }

  private Map<String, Object> totals(String sql) {
    Map<String, Object> totals = new TreeMap<>();
    jdbc.sql(sql).query((row, n) -> totals.put(row.getString("k"), row.getBigDecimal("v"))).list();
    return totals;
  }
}
