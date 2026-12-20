package dev.understudy.bank;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class BankRecordsTest {

  private BankRecords records;

  @BeforeEach
  void emptyBank() {
    var database = new DriverManagerDataSource(
        "jdbc:h2:mem:" + System.nanoTime() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
    Flyway.configure().dataSource(database).locations("classpath:db/bank").load().migrate();
    records = new BankRecords(JdbcClient.create(database));
    assertThat(records.add(application("A"))).isTrue();
  }

  @Test
  void keepsAnApplicationOnce() {
    assertThat(records.add(application("A"))).isFalse();
    assertThat(records.application("A")).usingRecursiveComparison()
        .withComparatorForType(BigDecimal::compareTo, BigDecimal.class).isEqualTo(application("A"));
  }

  @Test
  void repeatedJobsBookTheMoneyOnce() {
    records.book("A");
    records.book("A");
    records.payOut("A");
    records.payOut("A");
    assertThat(balances()).containsEntry("LOANS", new BigDecimal("165000.00"))
        .containsEntry("CUSTOMER_ACCOUNTS", new BigDecimal("-165000.00"));
    assertThat(balances().get("PAYOUT_CLEARING")).isZero();
  }

  @Test
  void aReversedBookingLeavesNothingBehind() {
    records.book("A");
    records.reverseBooking("A");
    assertThat(balances().values()).allSatisfy(balance -> assertThat(balance).isZero());
  }

  @Test
  void remembersWhoDecidedAndWhy() {
    records.decision("A", "DENY", "lender", List.of("CREDIT_HISTORY", "COLLATERAL"));
    records.status("A", "REFUSED");
    assertThat(records.find("A"))
        .contains(new ApplicationState("A", "REFUSED", "DENY", "lender", "CREDIT_HISTORY,COLLATERAL"));
  }

  @SuppressWarnings("unchecked")
  private Map<String, BigDecimal> balances() {
    return (Map<String, BigDecimal>) records.books().get("balances");
  }

  private static LoanApplication application(String id) {
    return new LoanApplication(id, new BigDecimal("165000"), null, true, 33, new BigDecimal("42.933"), "PURCHASE",
        "HOME", true, false);
  }
}
