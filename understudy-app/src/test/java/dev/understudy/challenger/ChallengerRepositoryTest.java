package dev.understudy.challenger;

import static dev.understudy.support.Fixtures.TASK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.understudy.domain.ConflictException;
import dev.understudy.learning.Backtest;
import dev.understudy.support.Fixtures;
import dev.understudy.support.TestDatabase;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ChallengerRepositoryTest {

  private final TestDatabase database = new TestDatabase();
  private final Backtest backtest = new Backtest(40, 10, 0.9, 0.8, 0.95);

  @AfterEach
  void close() {
    database.close();
  }

  @Test
  void storesTheTreeAndBacktestAsJsonAndReadsThemBack() {
    new ChallengerRepository(database.jdbc(), database.json()).insert(TASK, 1, Fixtures.tree(), backtest);

    // a fresh repository has an empty cache, so this reads and parses the stored JSON
    Challenger loaded = new ChallengerRepository(database.jdbc(), database.json()).current(TASK).orElseThrow();

    assertThat(loaded.version()).isEqualTo(1);
    assertThat(loaded.status()).isEqualTo(ChallengerStatus.SHADOW);
    assertThat(loaded.tree()).isEqualTo(Fixtures.tree());
    assertThat(loaded.backtest()).isEqualTo(backtest);
    assertThat(loaded.tree().predict(Map.of("claimAmount", 2500)).orElseThrow().ruleId()).isEqualTo("R2");
  }

  @Test
  void theCurrentChallengerIsTheNewestOneThatIsNotRetired() {
    ChallengerRepository challengers = new ChallengerRepository(database.jdbc(), database.json());
    assertThat(challengers.current(TASK)).isEmpty();
    assertThat(challengers.nextVersion(TASK)).isEqualTo(1);

    Challenger first = challengers.insert(TASK, 1, Fixtures.tree(), backtest);
    challengers.updateStatus(first, ChallengerStatus.RETIRED, "replaced by v2");
    challengers.insert(TASK, 2, Fixtures.tree(), backtest);

    assertThat(challengers.current(TASK)).get().extracting(Challenger::version).isEqualTo(2);
    assertThat(challengers.nextVersion(TASK)).isEqualTo(3);
  }

  @Test
  void aVersionClaimedByAConcurrentTrainingIsAConflict() {
    ChallengerRepository challengers = new ChallengerRepository(database.jdbc(), database.json());
    challengers.insert(TASK, 1, Fixtures.tree(), backtest);

    assertThatThrownBy(() -> challengers.insert(TASK, 1, Fixtures.tree(), backtest))
        .isInstanceOf(ConflictException.class)
        .hasMessageContaining("was just trained by another request");
  }

  @Test
  void aStatusChangeFromAStaleStatusIsRejected() {
    ChallengerRepository challengers = new ChallengerRepository(database.jdbc(), database.json());
    Challenger shadow = challengers.insert(TASK, 1, Fixtures.tree(), backtest);

    Challenger graduated = challengers.updateStatus(shadow, ChallengerStatus.GRADUATED, "proven");

    assertThat(graduated.status()).isEqualTo(ChallengerStatus.GRADUATED);
    assertThat(challengers.current(TASK).orElseThrow().statusReason()).isEqualTo("proven");
    assertThatThrownBy(() -> challengers.updateStatus(shadow, ChallengerStatus.RETIRED, "replaced"))
        .isInstanceOf(ConflictException.class)
        .hasMessageContaining("no longer SHADOW");
  }
}
