package dev.understudy.challenger;

import static dev.understudy.support.Fixtures.TASK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.understudy.domain.ConflictException;
import dev.understudy.learning.Backtest;
import dev.understudy.support.Fixtures;
import dev.understudy.support.TestDatabase;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ChallengerRepositoryTest {

  private final TestDatabase database = new TestDatabase();
  private final ChallengerRepository challengers = new ChallengerRepository(database.jdbc(), database.json());
  private final Backtest backtest = new Backtest(40, 10, 0.9, 0.8, 0.95);

  @AfterEach
  void close() {
    database.close();
  }

  @Test
  void storesTheTreeAndBacktestAsJsonAndReadsThemBack() {
    challengers.insert(TASK, 1, Fixtures.tree(), backtest, null, null, null, "trained on 50 decisions");

    // a fresh repository has an empty cache, so this reads and parses the stored JSON
    Challenger loaded = new ChallengerRepository(database.jdbc(), database.json()).current(TASK).orElseThrow();

    assertThat(loaded.version()).isEqualTo(1);
    assertThat(loaded.status()).isEqualTo(ChallengerStatus.SHADOW);
    assertThat(loaded.statusReason()).isEqualTo("trained on 50 decisions");
    assertThat(loaded.tree()).isEqualTo(Fixtures.tree());
    assertThat(loaded.backtest()).isEqualTo(backtest);
    assertThat(loaded.tree().predict(Map.of("claimAmount", 2500)).orElseThrow().ruleId()).isEqualTo("R2");
  }

  @Test
  void theCurrentChallengerIsTheNewestOneThatIsNotRetired() {
    assertThat(challengers.current(TASK)).isEmpty();
    assertThat(challengers.nextVersion(TASK)).isEqualTo(1);

    Challenger first = insert(1);
    challengers.updateStatus(first, ChallengerStatus.RETIRED, "replaced by v2");
    insert(2);

    assertThat(challengers.current(TASK)).get().extracting(Challenger::version).isEqualTo(2);
    assertThat(challengers.nextVersion(TASK)).isEqualTo(3);
  }

  @Test
  void aVersionClaimedByAConcurrentTrainingIsNotInsertedTwice() {
    Challenger first = insert(1);

    assertThat(challengers.insert(TASK, 1, Fixtures.tree(), backtest, null, null, null, "trained again")).isEmpty();
    assertThat(challengers.current(TASK)).contains(first);
  }

  @Test
  void aStatusChangeFromAStaleStatusIsRejected() {
    Challenger shadow = insert(1);

    Challenger graduated = challengers.updateStatus(shadow, ChallengerStatus.GRADUATED, "proven");

    assertThat(graduated.status()).isEqualTo(ChallengerStatus.GRADUATED);
    assertThat(challengers.current(TASK).orElseThrow().statusReason()).isEqualTo("proven");
    assertThatThrownBy(() -> challengers.updateStatus(shadow, ChallengerStatus.RETIRED, "replaced"))
        .isInstanceOf(ConflictException.class)
        .hasMessageContaining("no longer SHADOW");
  }

  @Test
  void everyStatusChangeIsAppendedToTheHistory() {
    Challenger shadow = insert(1);
    Challenger graduated = challengers.updateStatus(shadow, ChallengerStatus.GRADUATED, "proven");
    challengers.updateStatus(graduated, ChallengerStatus.DEMOTED, "drift");
    assertThatThrownBy(() -> challengers.updateStatus(shadow, ChallengerStatus.RETIRED, "stale"))
        .isInstanceOf(ConflictException.class);

    List<String> history = database.jdbc().sql("""
            SELECT COALESCE(from_status, '-') || ' > ' || status || ': ' || reason FROM challenger_status_change
            WHERE challenger_id = :id ORDER BY id""")
        .param("id", shadow.id())
        .query(String.class)
        .list();
    assertThat(history).containsExactly("- > SHADOW: trained", "SHADOW > GRADUATED: proven", "GRADUATED > DEMOTED: drift");
  }

  private Challenger insert(int version) {
    return challengers.insert(TASK, version, Fixtures.tree(), backtest, null, null, null, "trained").orElseThrow();
  }
}
