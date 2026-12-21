package dev.understudy.capture;

import static dev.understudy.support.Fixtures.APPROVE;
import static dev.understudy.support.Fixtures.OUTCOME;
import static dev.understudy.support.Fixtures.TASK;
import static org.assertj.core.api.Assertions.assertThat;

import dev.understudy.capture.TaskEvent.Lifecycle;
import dev.understudy.challenger.AgreementStats;
import dev.understudy.challenger.Challenger;
import dev.understudy.challenger.ChallengerRepository;
import dev.understudy.challenger.ChallengerService;
import dev.understudy.challenger.PredictionRepository;
import dev.understudy.challenger.ShadowService;
import dev.understudy.config.UnderstudyProperties;
import dev.understudy.learning.Backtest;
import dev.understudy.learning.DecisionTree;
import dev.understudy.learning.DecisionTree.Condition;
import dev.understudy.learning.DecisionTree.Node;
import dev.understudy.learning.FeatureType;
import dev.understudy.reader.StubModel;
import dev.understudy.reader.TextReader;
import dev.understudy.support.Fixtures;
import dev.understudy.support.TestDatabase;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;

/** Capture, background reading and shadow prediction together, on a real database and over real HTTP. */
class TextReadingServiceTest {

  private static final long KEY = 42;
  private static final Map<String, Object> VARIABLES =
      Map.of("claimAmount", 500, "description", "My arm hurts", OUTCOME, "APPROVE");

  private final TestDatabase database = new TestDatabase();
  private final StubModel model = new StubModel();
  private final UnderstudyProperties properties = Fixtures.readingProperties(model.url());
  private final ObservationRepository observations = new ObservationRepository(database.jdbc(), database.json());
  private final PredictionRepository predictions = new PredictionRepository(database.jdbc(), database.json());
  private final PendingTextRepository pending = new PendingTextRepository(database.jdbc(), database.json());
  private final ChallengerRepository stored = new ChallengerRepository(database.jdbc(), database.json());
  private final ChallengerService challengers =
      new ChallengerService(stored, predictions, observations, properties, Fixtures.metrics());
  private final ShadowService shadow = new ShadowService(challengers, predictions, properties, Fixtures.metrics());
  private final CaptureService capture = new CaptureService(observations, pending, shadow, properties);
  private final TextReadingService reading = new TextReadingService(
      pending, observations, shadow, new TextReader(properties, database.json()), properties, Fixtures.metrics(),
      new TransactionTemplate(database.transactions()));
  private Challenger challenger;

  /** Approves every claim that mentions an injury. */
  @BeforeEach
  void injuryChallenger() {
    DecisionTree tree = new DecisionTree(
        Map.of("injury", FeatureType.STRING),
        new Node.Split("injury", new Condition.EqualTo("\"YES\""),
            new Node.Leaf("R1", APPROVE, 40, 0.95), new Node.Leaf("R2", Fixtures.REVIEW, 40, 0.95)), 80);
    challenger = stored.insert(TASK, 1, tree, new Backtest(40, 10, 1, 1, 1), properties.readerOf(TASK), null, null, "trained")
        .orElseThrow();
  }

  @AfterEach
  void close() {
    model.close();
    database.close();
  }

  @Test
  void predictsOnceTheTextIsReadAndForgetsTheText() {
    model.answers("{\"injury\": \"YES\"}");
    capture.record(event(Lifecycle.CREATING));
    assertThat(predictionCount()).as("the person's task never waits for the model").isZero();

    reading.readPending();
    capture.record(event(Lifecycle.COMPLETING));

    assertThat(challengers.liveStats(challenger)).isEqualTo(new AgreementStats(1, 0, 1, 1, 1));
    assertThat(pendingCount()).isZero();
    assertThat(database.jdbc().sql("SELECT inputs FROM observation").query(String.class).single())
        .contains("\"injury\":\"YES\"").doesNotContain("arm");
  }

  @Test
  void scoresThePredictionWhenThePersonWasFasterThanTheModel() {
    model.answers("{\"injury\": \"YES\"}");
    capture.record(event(Lifecycle.CREATING));
    capture.record(event(Lifecycle.COMPLETING));

    reading.readPending();

    assertThat(challengers.liveStats(challenger)).isEqualTo(new AgreementStats(1, 0, 1, 1, 1));
    assertThat(observations.decidedExamples(TASK, null, 10)).singleElement()
        .satisfies(example -> assertThat(example.features()).containsEntry("injury", "YES"));
  }

  @Test
  void anOutageIsRetriedLaterAndFinallyCountsAsAbstained() {
    model.fails(503);
    capture.record(event(Lifecycle.CREATING));
    capture.record(event(Lifecycle.COMPLETING));
    reading.readPending();
    reading.readPending();
    assertThat(model.requests()).as("the lease is also the retry delay").hasSize(1);

    for (int attempt = 2; attempt <= 5; attempt++) {
      assertThat(pendingCount()).isEqualTo(1);
      expireLease();
      reading.readPending();
    }

    assertThat(pendingCount()).isZero();
    assertThat(challengers.liveStats(challenger)).isEqualTo(new AgreementStats(1, 1, 0, 0, 0));
  }

  @Test
  void evidenceIsVoidWhenTheModelChanges() {
    assertThat(challengers.readerChanged(challenger)).isFalse();
    ChallengerService withoutModel =
        new ChallengerService(stored, predictions, observations, Fixtures.properties(), Fixtures.metrics());
    assertThat(withoutModel.readerChanged(challenger)).isTrue();
    assertThat(withoutModel.readiness(challenger).blockers())
        .contains("the language model or its questions changed since training; train a new challenger");
  }

  private void expireLease() {
    database.jdbc().sql("UPDATE pending_text SET claimed_until = :past")
        .param("past", Timestamp.from(Instant.now().minusSeconds(1))).update();
  }

  private long pendingCount() {
    return database.jdbc().sql("SELECT COUNT(*) FROM pending_text").query(Long.class).single();
  }

  private long predictionCount() {
    return database.jdbc().sql("SELECT COUNT(*) FROM prediction").query(Long.class).single();
  }

  private static TaskEvent event(Lifecycle lifecycle) {
    return new TaskEvent(lifecycle, TASK, KEY, 7L, "dana", VARIABLES, Instant.now());
  }
}
