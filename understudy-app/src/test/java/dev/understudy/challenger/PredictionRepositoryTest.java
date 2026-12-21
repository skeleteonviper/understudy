package dev.understudy.challenger;

import static dev.understudy.support.Fixtures.APPROVE;
import static dev.understudy.support.Fixtures.REVIEW;
import static dev.understudy.support.Fixtures.TASK;
import static org.assertj.core.api.Assertions.assertThat;

import dev.understudy.capture.ObservationRepository;
import dev.understudy.capture.TaskEvent;
import dev.understudy.capture.TaskEvent.Lifecycle;
import dev.understudy.learning.Backtest;
import dev.understudy.learning.DecisionTree.Verdict;
import dev.understudy.support.Fixtures;
import dev.understudy.support.TestDatabase;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;

class PredictionRepositoryTest {

  private final TestDatabase database = new TestDatabase();
  private final PredictionRepository predictions = new PredictionRepository(database.jdbc(), database.json());
  private final ObservationRepository observations = new ObservationRepository(database.jdbc(), database.json());
  private final long challengerId = new ChallengerRepository(database.jdbc(), database.json())
      .insert(TASK, 1, Fixtures.tree(), new Backtest(40, 10, 1, 1, 1), null, null, null, "trained")
      .orElseThrow()
      .id();

  @AfterEach
  void close() {
    database.close();
  }

  @Test
  void aRedeliveredPredictionIsStoredOnce() {
    assertThat(predictions.save(1, challengerId, Optional.of(new Verdict(APPROVE, 0.95, "R1")))).isTrue();
    assertThat(predictions.save(1, challengerId, Optional.of(new Verdict(APPROVE, 0.95, "R1")))).isFalse();
  }

  /**
   * A listener job redelivered to another replica is recorded in a capture transaction of its own.
   * Its duplicate writes must not fail: on PostgreSQL a failed statement aborts the transaction, and
   * every later statement of the capture would fail with it.
   */
  @Test
  void aRedeliveredCreationLeavesTheCaptureTransactionUsable() {
    TaskEvent created = new TaskEvent(Lifecycle.CREATING, TASK, 1, 7L, null, Map.of("claimAmount", 300), Instant.now());
    observations.open(created, created.variables());
    predictions.save(1, challengerId, Optional.of(new Verdict(APPROVE, 0.95, "R1")));

    long scored = new TransactionTemplate(database.transactions()).execute(status -> {
      assertThat(observations.open(created, created.variables())).isFalse();
      assertThat(predictions.save(1, challengerId, Optional.of(new Verdict(APPROVE, 0.95, "R1")))).isFalse();
      return (long) predictions.score(1, APPROVE).size();
    });

    assertThat(scored).isEqualTo(1);
    assertThat(predictions.stats(challengerId, 0.9)).isEqualTo(new AgreementStats(1, 0, 1, 1, 1));
  }

  @Test
  void scoresAgreementDisagreementAndAbstentionOnlyOnce() {
    predictions.save(1, challengerId, Optional.of(new Verdict(APPROVE, 0.95, "R1"))); // confident, agrees
    predictions.save(2, challengerId, Optional.of(new Verdict(APPROVE, 0.95, "R1"))); // confident, disagrees
    predictions.save(3, challengerId, Optional.of(new Verdict(REVIEW, 0.6, "R2")));   // unsure, agrees
    predictions.save(4, challengerId, Optional.empty());                              // abstains
    predictions.save(5, challengerId, Optional.of(new Verdict(APPROVE, 0.95, "R1"))); // not decided yet

    assertThat(predictions.score(1, APPROVE)).containsExactly(new ScoredPrediction(APPROVE, 0.95, APPROVE));
    assertThat(predictions.score(2, REVIEW)).containsExactly(new ScoredPrediction(APPROVE, 0.95, REVIEW));
    assertThat(predictions.score(3, REVIEW)).containsExactly(new ScoredPrediction(REVIEW, 0.6, REVIEW));
    assertThat(predictions.score(4, REVIEW)).containsExactly(new ScoredPrediction(null, 0.0, REVIEW));
    assertThat(predictions.score(1, REVIEW)).as("already scored").isEmpty();

    assertThat(predictions.stats(challengerId, 0.9)).isEqualTo(new AgreementStats(4, 1, 2, 2, 1));
    assertThat(predictions.stats(challengerId + 1, 0.9)).isEqualTo(AgreementStats.NONE);
  }

  @Test
  void recentStatsCountOnlyTheNewestConfidentDecisions() {
    predictions.save(1, challengerId, Optional.of(new Verdict(APPROVE, 0.95, "R1")));
    predictions.save(2, challengerId, Optional.of(new Verdict(APPROVE, 0.95, "R1")));
    predictions.save(3, challengerId, Optional.of(new Verdict(REVIEW, 0.6, "R2")));
    predictions.save(4, challengerId, Optional.of(new Verdict(APPROVE, 0.95, "R1")));
    predictions.score(1, REVIEW);
    predictions.score(2, APPROVE);
    predictions.score(3, REVIEW);
    predictions.score(4, APPROVE);

    // the window of two holds tasks 4 and 2: task 3 is not confident, task 1 is older
    assertThat(predictions.recentConfidentStats(challengerId, 0.9, 2, Instant.EPOCH)).isEqualTo(new AgreementStats(2, 0, 2, 2, 2));
  }

  @Test
  void listsDisagreementsWithWhatThePersonSawAndDecided() {
    decide(1, Map.of("claimAmount", 500), REVIEW);
    decide(2, Map.of("claimAmount", 700), APPROVE);
    predictions.save(1, challengerId, Optional.of(new Verdict(APPROVE, 0.95, "R1")));
    predictions.save(2, challengerId, Optional.of(new Verdict(APPROVE, 0.95, "R1")));
    predictions.score(1, REVIEW);
    predictions.score(2, APPROVE);

    assertThat(predictions.disagreements(challengerId, 0.9, 10)).singleElement().satisfies(disagreement -> {
      assertThat(disagreement.userTaskKey()).isEqualTo(1);
      assertThat(disagreement.inputs()).isEqualTo(Map.of("claimAmount", 500));
      assertThat(disagreement.humanDecision()).isEqualTo(REVIEW);
      assertThat(disagreement.decidedBy()).isEqualTo("dana");
      assertThat(disagreement.predicted()).isEqualTo(APPROVE);
      assertThat(disagreement.ruleId()).isEqualTo("R1");
    });
  }

  @Test
  void oldDecisionsAreBlankedUnlessACurrentChallengerWasCheckedAgainstThem() {
    Map<String, Object> inputs = Map.of("claimAmount", 500);
    decide(1, inputs, REVIEW);
    decide(2, inputs, REVIEW);
    observations.open(new TaskEvent(Lifecycle.CREATING, TASK, 3, 7L, null, inputs, Instant.now()), inputs);
    predictions.save(1, challengerId, Optional.of(new Verdict(APPROVE, 0.95, "R1")));
    predictions.score(1, REVIEW);
    var volumes = observations.volumes();

    assertThat(observations.forgetClosedBefore(Instant.now().minusSeconds(3600))).as("none is old enough").isZero();
    assertThat(observations.forgetClosedBefore(Instant.now().plusSeconds(1))).as("only task 2").isEqualTo(1);
    assertThat(observations.countDecided(TASK, null)).isEqualTo(1);

    database.jdbc().sql("UPDATE challenger SET status = 'RETIRED'").update();
    assertThat(observations.forgetClosedBefore(Instant.now().plusSeconds(1))).isEqualTo(1);
    assertThat(database.jdbc().sql("SELECT decided_by FROM observation WHERE inputs IS NULL").query(String.class).list())
        .containsExactly(null, null);
    assertThat(database.jdbc().sql("SELECT outcome FROM observation WHERE inputs IS NULL").query(String.class).list())
        .containsExactly(REVIEW, REVIEW);
    assertThat(observations.volumes()).isEqualTo(volumes);
  }

  private void decide(long key, Map<String, Object> inputs, String outcome) {
    TaskEvent event = new TaskEvent(Lifecycle.COMPLETING, TASK, key, 7L, "dana", inputs, Instant.now());
    observations.decide(event, inputs, outcome);
  }
}
