package dev.understudy.bank.branch;

import static org.assertj.core.api.Assertions.assertThat;

import dev.understudy.bank.UnderwritingDecision.Decision;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import org.junit.jupiter.api.Test;

class HmdaRegisterTest {

  private static final String CSV = """
      activity_year,lei,state_code,derived_race,action_taken,loan_purpose,lien_status,open-end_line_of_credit,loan_amount,loan_to_value_ratio,\
      occupancy_type,income,debt_to_income_ratio,denial_reason-1,denial_reason-2
      2023,L,VT,"Some, value",1,1,1,2,165000.0,42.933,1,85,41,10,
      2023,L,VT,Other,3,2,2,1,25000.0,NA,3,NA,>60%,3,1
      2023,L,VT,Other,2,32,1,2,95000.0,80,1,120,20%-<30%,10,
      2023,OTHER,VT,Other,1,1,1,2,95000.0,80,1,120,41,10,
      2023,L,VT,Other,4,1,1,2,95000.0,80,1,120,41,10,
      """;

  private final List<RecordedApplication> applications =
      new HmdaRegister(new BranchProperties("", Path.of("unused"), "L", 7)).parse(CSV).stream()
          .sorted(Comparator.comparing(recorded -> recorded.application().id())).toList();

  @Test
  void readsAPaidOutLoan() {
    RecordedApplication first = applications.getFirst();
    assertThat(first.decision()).isEqualTo(Decision.APPROVE);
    assertThat(first.accepted()).isTrue();
    assertThat(first.reasons()).isEmpty();
    assertThat(first.application().id()).isEqualTo("VT-2023-00001");
    assertThat(first.application().debtRatio()).isEqualTo(41);
    assertThat(first.application().purpose()).isEqualTo("PURCHASE");
    assertThat(first.application().firstLien()).isTrue();
    assertThat(first.application().creditLine()).isFalse();
  }

  @Test
  void readsARefusalWithItsReasonsAndMissingValues() {
    RecordedApplication second = applications.get(1);
    assertThat(second.decision()).isEqualTo(Decision.DENY);
    assertThat(second.reasons()).containsExactly("CREDIT_HISTORY", "DEBT_TO_INCOME");
    assertThat(second.application().loanToValue()).isNull();
    assertThat(second.application().income()).isNull();
    assertThat(second.application().incomeWaived()).isTrue();
    assertThat(second.application().debtRatio()).isEqualTo(65);
  }

  @Test
  void anOfferThatWasNotTakenIsStillAnApproval() {
    assertThat(applications.getLast().decision()).isEqualTo(Decision.APPROVE);
    assertThat(applications.getLast().accepted()).isFalse();
  }

  @Test
  void leavesOutOtherLendersAndApplicationsWithoutADecision() {
    assertThat(applications).hasSize(3);
  }
}
