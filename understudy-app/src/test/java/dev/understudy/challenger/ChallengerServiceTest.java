package dev.understudy.challenger;

import static dev.understudy.support.Fixtures.APPROVE;
import static dev.understudy.support.Fixtures.REVIEW;
import static dev.understudy.support.Fixtures.TASK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.understudy.capture.ObservationRepository;
import dev.understudy.capture.TaskEvent;
import dev.understudy.capture.TaskEvent.Lifecycle;
import dev.understudy.domain.ConflictException;
import dev.understudy.domain.NotFoundException;
import dev.understudy.domain.TaskRef;
import dev.understudy.learning.DecisionTree.Verdict;
import dev.understudy.support.Fixtures;
import dev.understudy.support.TestDatabase;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The challenger lifecycle rules, run against the real schema. */
class ChallengerServiceTest {

  private final TestDatabase database = new TestDatabase();
  private final ObservationRepository observations = new ObservationRepository(database.jdbc(), database.json());
  private final PredictionRepository predictions = new PredictionRepository(database.jdbc(), database.json());
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final ChallengerService challengers = new ChallengerService(
      new ChallengerRepository(database.jdbc(), database.json()),
      predictions,
      observations,
      Fixtures.properties(),
      Fixtures.metrics(registry));

  @AfterEach
  void close() {
    database.close();
  }

  @Test
  void trainsAShadowChallengerThatLearnedThePeoplesRule() {
    decideClaims(40);

    Challenger trained = challengers.train(TASK);

    assertThat(trained.version()).isEqualTo(1);
    assertThat(trained.status()).isEqualTo(ChallengerStatus.SHADOW);
    assertThat(trained.backtest().testSize()).isEqualTo(8);
    assertThat(trained.backtest().agreement()).isEqualTo(1.0);
    assertThat(trained.tree().predict(Map.of("claimAmount", 300, "claimType", "GLASS")))
        .get().extracting(Verdict::label).isEqualTo(APPROVE);
    assertThat(challengers.current(TASK)).contains(trained);
    assertThat(registry.get("understudy.challengers.trained").tags("process", "claim-triage", "element", "triage-claim")
        .counter().count()).isEqualTo(1);
  }

  @Test
  void retrainingRetiresThePreviousVersion() {
    decideClaims(40);
    Challenger first = challengers.train(TASK);

    Challenger second = challengers.train(TASK);

    assertThat(second.version()).isEqualTo(2);
    assertThat(challengers.current(TASK)).get().extracting(Challenger::id).isEqualTo(second.id());
    assertThat(database.jdbc().sql("SELECT status FROM challenger WHERE id = :id").param("id", first.id())
        .query(String.class).single()).isEqualTo("RETIRED");
  }

  @Test
  void refusesToTrainWithoutPolicyOrWithTooFewDecisions() {
    assertThatThrownBy(() -> challengers.train(new TaskRef("onboarding", "review-documents")))
        .isInstanceOf(NotFoundException.class);

    decideClaims(9);
    assertThatThrownBy(() -> challengers.train(TASK))
        .isInstanceOf(ConflictException.class)
        .hasMessageContaining("has 9 decided tasks; training needs at least 10");
  }

  @Test
  void readinessNamesWhatIsMissingWithNumbers() {
    decideClaims(40);
    Challenger challenger = challengers.train(TASK);
    shadowDecisions(challenger, 1, 8, APPROVE);
    shadowDecisions(challenger, 100, 1, REVIEW);

    assertThat(challengers.readiness(challenger).blockers()).containsExactly(
        "needs 1 more confident shadow decisions (9 of 10)",
        "confident agreement 88.9% is below the 95.0% threshold");
  }

  @Test
  void graduatesOnlyWhenProvenAndDemotesOnlyWhenGraduated() {
    decideClaims(40);
    Challenger challenger = challengers.train(TASK);
    assertThatThrownBy(() -> challengers.markGraduated(challenger))
        .isInstanceOfSatisfying(ConflictException.class, conflict ->
            assertThat(conflict.reasons()).containsExactly("needs 10 more confident shadow decisions (0 of 10)"));
    assertThatThrownBy(() -> challengers.demote(TASK, "manual"))
        .isInstanceOf(ConflictException.class)
        .hasMessageContaining("only a graduated challenger can be demoted");

    shadowDecisions(challenger, 1, 10, APPROVE);
    Challenger graduated = challengers.markGraduated(challenger);

    assertThat(graduated.status()).isEqualTo(ChallengerStatus.GRADUATED);
    assertThat(graduated.statusReason()).isEqualTo("confident agreement 100.0% over 10 shadow decisions");
    assertThat(registry.get("understudy.graduations").counter().count()).as("only the successful graduation").isEqualTo(1);
    assertThat(challengers.readiness(graduated).blockers())
        .containsExactly("challenger is GRADUATED; only SHADOW or DEMOTED challengers can graduate");
    assertThatThrownBy(() -> challengers.train(TASK))
        .isInstanceOf(ConflictException.class)
        .hasMessageContaining("demote before retraining");

    Challenger demoted = challengers.demote(TASK, "manual: new regulation");
    assertThat(demoted.status()).isEqualTo(ChallengerStatus.DEMOTED);
    assertThat(demoted.statusReason()).isEqualTo("manual: new regulation");
  }

  @Test
  void demotingATaskWithoutChallengerIsNotFound() {
    assertThatThrownBy(() -> challengers.demote(TASK, "manual")).isInstanceOf(NotFoundException.class);
  }

  /** Claims under 1000 approved, the rest reviewed: a rule the challenger can learn exactly. */
  private void decideClaims(int count) {
    for (int i = 0; i < count; i++) {
      int amount = 100 + (i % 20) * 100;
      Map<String, Object> inputs = Map.of("claimAmount", amount, "claimType", i % 2 == 0 ? "GLASS" : "THEFT");
      TaskEvent event = new TaskEvent(
          Lifecycle.COMPLETING, TASK, 10_000 + i, 7L, "dana", inputs, Instant.ofEpochSecond(1_700_000_000L + i));
      observations.decide(event, inputs, amount < 1000 ? APPROVE : REVIEW);
    }
  }

  /** Confident shadow predictions of APPROVE, scored against the given human decision. */
  private void shadowDecisions(Challenger challenger, long firstKey, int count, String humanDecision) {
    for (long key = firstKey; key < firstKey + count; key++) {
      predictions.save(key, challenger.id(), Optional.of(new Verdict(APPROVE, 0.95, "R1")));
      predictions.score(key, humanDecision);
    }
  }
}
