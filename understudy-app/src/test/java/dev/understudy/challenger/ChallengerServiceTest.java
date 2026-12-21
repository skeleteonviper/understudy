package dev.understudy.challenger;

import static dev.understudy.support.Fixtures.APPROVE;
import static dev.understudy.support.Fixtures.REVIEW;
import static dev.understudy.support.Fixtures.TASK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.understudy.capture.ObservationRepository;
import dev.understudy.capture.TaskEvent;
import dev.understudy.capture.TaskEvent.Lifecycle;
import dev.understudy.config.UnderstudyProperties.Graduation;
import dev.understudy.config.UnderstudyProperties;
import dev.understudy.config.UnderstudyProperties.TaskPolicy;
import dev.understudy.domain.BusyException;
import dev.understudy.domain.ConflictException;
import dev.understudy.domain.NotFoundException;
import dev.understudy.domain.TaskRef;
import dev.understudy.learning.DecisionTree.Verdict;
import dev.understudy.learning.Example;
import dev.understudy.learning.Range;
import dev.understudy.support.Fixtures;
import dev.understudy.support.Replicas;
import dev.understudy.support.Replicas.Outcome;
import dev.understudy.support.TestDatabase;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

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
    SecurityContextHolder.clearContext();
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
  void firstChallengerTrainingNeverReplacesAChallenger() {
    decideClaims(40);
    Challenger first = challengers.train(TASK);

    assertThat(challengers.trainFirst(TASK)).isEmpty();

    assertThat(challengers.current(TASK)).contains(first);
    assertThat(challengers.challenger(TASK, 2)).isEmpty();
  }

  @Test
  void twoReplicasTrainingTheFirstChallengerAtOnceCreateExactlyOne() {
    decideClaims(40);
    Replicas replicas = new Replicas(database);
    Queue<ChallengerService> replica = replicaServices(replicas);

    List<Outcome<Optional<Challenger>>> outcomes = replicas.run(() -> replica.remove().trainFirst(TASK));

    assertThat(outcomes).allMatch(Outcome::succeeded);
    assertThat(outcomes).filteredOn(outcome -> outcome.value().isPresent()).hasSize(1);
    assertThat(challengerRows()).containsExactly("1 SHADOW");
    assertThat(statusChangeCount()).isEqualTo(1);
  }

  @Test
  void twoReplicasRetrainingAtOnceLeaveExactlyOneCurrentChallenger() {
    decideClaims(40);
    challengers.train(TASK);
    Replicas replicas = new Replicas(database);
    Queue<ChallengerService> replica = replicaServices(replicas);

    List<Outcome<Challenger>> outcomes = replicas.run(() -> replica.remove().train(TASK));

    assertThat(outcomes).filteredOn(Outcome::succeeded).hasSize(1);
    assertThat(outcomes).filteredOn(outcome -> !outcome.succeeded())
        .singleElement()
        .satisfies(lost -> assertThat(lost.failure()).isInstanceOf(ConflictException.class));
    assertThat(challengerRows()).containsExactly("1 RETIRED", "2 SHADOW");
    assertThat(statusChangeCount()).as("v1 trained and retired, v2 trained").isEqualTo(3);
  }

  @Test
  void aNodeTrainsOneChallengerAtATimeFromTheNewestDecisionsOnly() {
    decideClaims(40);
    AtomicReference<ChallengerService> self = new AtomicReference<>();
    AtomicInteger limit = new AtomicInteger();
    self.set(new ChallengerService(new ChallengerRepository(database.jdbc(), database.json()), predictions,
        new ObservationRepository(database.jdbc(), database.json()) {
          @Override
          public List<Example> decidedExamples(TaskRef task, Instant from, int most) {
            limit.set(most);
            assertThatThrownBy(() -> self.get().trainFirst(TASK)).isInstanceOf(BusyException.class);
            return super.decidedExamples(task, from, 30);
          }
        }, Fixtures.properties(), Fixtures.metrics()));

    assertThat(self.get().train(TASK).tree().trainedOn()).isEqualTo(30);
    assertThat(limit).hasValue(Fixtures.properties().learning().maxTrainingDecisions());
    assertThat(observations.decidedExamples(TASK, null, 3)).as("the newest, oldest first")
        .isEqualTo(observations.decidedExamples(TASK, null, 40).subList(37, 40));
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
        "confident agreement 88.9% is below the 95.0% threshold",
        "8 of 9 agreed, which proves only 57.1% agreement; 70.0% must be proven",
        "1 confident disagreements need a second person's review",
        "no single rule may decide on its own yet: each needs 1 checked decisions at 95.0% agreement");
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
  void aSecondPersonsReviewSettlesWhoWasRight() {
    decideClaims(40);
    Challenger challenger = challengers.train(TASK);
    shadowDecisions(challenger, 1, 10, APPROVE);
    disagreement(challenger, 100, "dana");
    disagreement(challenger, 101, "system:understudy");

    assertThatThrownBy(() -> challengers.review(TASK, 101, Review.CHALLENGER, "mine"))
        .isInstanceOf(ConflictException.class).hasMessageContaining("another person must review it");
    assertThatThrownBy(() -> challengers.review(TASK, 1, Review.CHALLENGER, "they agreed"))
        .isInstanceOf(NotFoundException.class);

    challengers.review(TASK, 100, Review.CHALLENGER, "dana overlooked the amount");
    assertThat(challengers.deciders(challenger)).isEqualTo(2);

    assertThat(challengers.liveStats(challenger).confidentAgreed()).isEqualTo(11);
    assertThat(challengers.recentStats(challenger).confidentAgreed()).isEqualTo(9);
    assertThat(challengers.disagreements(challenger, 10)).extracting(Disagreement::userTaskKey).containsExactly(101L, 100L);
    assertThatThrownBy(() -> challengers.review(TASK, 100, Review.PERSON, "changed my mind"))
        .isInstanceOf(ConflictException.class).hasMessageContaining("already reviewed");
  }

  @Test
  void aReviewerIsNoSecondPersonForTheirOwnDecisionHoweverTheNameIsWritten() {
    decideClaims(40);
    Challenger challenger = challengers.train(TASK);
    disagreement(challenger, 100, "Dana@Example.com");
    signedIn("subject-1", "dana", "dana@example.com");

    assertThatThrownBy(() -> challengers.review(TASK, 100, Review.CHALLENGER, "mine"))
        .isInstanceOf(ConflictException.class).hasMessageContaining("another person must review it");
  }

  @Test
  void fourEyesNeedsToKnowWhoDecided() {
    decideClaims(40);
    Challenger challenger = challengers.train(TASK);
    disagreement(challenger, 100, "");
    UnderstudyProperties plain = Fixtures.properties();
    ChallengerService strict = new ChallengerService(
        new ChallengerRepository(database.jdbc(), database.json()), predictions, observations,
        new UnderstudyProperties(plain.workers(), plain.tasks(), plain.learning(),
            new Graduation(0.9, 0.95, 10, 0.05, 0.9, 10, 0.7, 1, true, Duration.ofSeconds(30), Duration.ofHours(1)), plain.reader(), plain.git(), null),
        Fixtures.metrics(registry));

    assertThatThrownBy(() -> strict.review(TASK, 100, Review.CHALLENGER, "wrong"))
        .isInstanceOf(ConflictException.class).hasMessageContaining("named nobody");
    challengers.review(TASK, 100, Review.CHALLENGER, "wrong");
  }

  @Test
  void onlyDecisionsMadeAfterADemotionCanUndoIt() {
    decideClaims(40);
    Challenger challenger = challengers.train(TASK);
    shadowDecisions(challenger, 1, 20, APPROVE);
    challengers.markGraduated(challenger);
    disagreement(challenger, 100, "erin");
    signedIn("subject-1", "dana", "dana@example.com");
    Challenger demoted = challengers.demote(TASK, "manual");
    challengers.review(TASK, 100, Review.CHALLENGER, "erin was wrong");

    assertThat(challengers.recentStats(demoted).confident()).isZero();
    assertThat(challengers.readiness(demoted).blockers()).containsExactly(
        "demoted: the last 10 confident decisions since then must reach the 95.0% threshold (now 0 at 0.0%)");

    shadowDecisions(challenger, 200, 10, APPROVE);
    assertThat(challengers.readiness(demoted).ready()).isTrue();

    assertThat(challengers.statusChangedByCurrentUser(demoted)).isTrue();
    assertThat(challengers.reviewedByCurrentUser(demoted)).isTrue();
    signedIn("subject-1", "dana-renamed", "new@example.com");
    assertThat(challengers.statusChangedByCurrentUser(demoted)).as("the same account").isTrue();
    assertThat(challengers.reviewedByCurrentUser(demoted)).isTrue();
    signedIn("subject-2", "erin", "erin@example.com");
    assertThat(challengers.statusChangedByCurrentUser(demoted)).isFalse();
    assertThat(challengers.reviewedByCurrentUser(demoted)).isFalse();
  }

  private static void signedIn(String subject, String name, String email) {
    Jwt token = Jwt.withTokenValue("token").header("alg", "none").subject(subject).claim("email", email).build();
    SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(token, List.of(), name));
  }

  @Test
  void aRuleDecidesOnItsOwnOnlyWithItsOwnEvidence() {
    decideClaims(40);
    Challenger challenger = challengers.train(TASK);
    assertThat(challengers.ruleEvidence(challenger)).noneMatch(RuleEvidence::automated);

    shadowDecisions(challenger, 1, 10, APPROVE);
    assertThat(challengers.ruleEvidence(challenger)).filteredOn(RuleEvidence::automated)
        .containsExactly(new RuleEvidence("R1", 10, 10, true));

    shadowDecisions(challenger, 100, 1, REVIEW);
    assertThat(challengers.ruleEvidence(challenger)).as("10 of 11 is below 95%").noneMatch(RuleEvidence::automated);
  }

  @Test
  void learnsOnlyFromTasksCreatedSinceTheLearnFromDate() {
    decideClaims(40);
    Challenger old = challengers.train(TASK);
    ChallengerService restarted = service(Instant.ofEpochSecond(1_700_000_000L + 15));

    assertThat(restarted.learningRestarted(old)).isTrue();
    assertThat(restarted.readiness(old).blockers()).contains("learn-from changed since training; train a new challenger");

    Challenger trained = restarted.train(TASK);

    assertThat(trained.tree().trainedOn()).isEqualTo(25);
    assertThat(restarted.learningRestarted(restarted.current(TASK).orElseThrow())).isFalse();
    assertThat(challengers.learningRestarted(trained)).isTrue(); // taking the date away again counts as well
    assertThatThrownBy(() -> service(Instant.ofEpochSecond(1_700_000_000L + 35)).train(TASK))
        .isInstanceOf(ConflictException.class)
        .hasMessageContaining("has 5 decided tasks since 2023-11-14T22:13:55Z; training needs at least 10");
  }

  @Test
  void aLimitChangedAfterTrainingStopsTheChallenger() {
    decideClaims(40);
    ChallengerService limited = service(Map.of("claimAmount", new Range(null, 1500.0)), Map.of("claimType", "OTHER"));
    Challenger trained = limited.train(TASK);
    assertThat(limited.policyChanged(limited.current(TASK).orElseThrow())).isFalse();

    ChallengerService tightened = service(Map.of("claimAmount", new Range(null, 900.0)), Map.of("claimType", "OTHER"));
    assertThat(tightened.policyChanged(trained)).isTrue();
    assertThat(tightened.readiness(trained).blockers())
        .contains("the policy's inputs, outcome, limits or when-missing changed since training; train a new challenger");
    assertThat(service(Map.of("claimAmount", new Range(null, 1500.0)), Map.of()).policyChanged(trained)).isTrue();
  }

  @Test
  void aChallengerFromBeforeFingerprintsStopsOnlyWhenItsTreeContradictsThePolicy() {
    decideClaims(40);
    Map<String, Range> limits = Map.of("claimAmount", new Range(null, 1500.0));
    Map<String, Object> missing = Map.of("claimAmount", 100, "claimType", "OTHER");
    service(limits, missing).train(TASK);
    database.jdbc().sql("UPDATE challenger SET policy_fingerprint = NULL").update();
    Challenger old = new ChallengerRepository(database.jdbc(), database.json()).current(TASK).orElseThrow();

    assertThat(service(limits, missing).policyChanged(old)).as("the same policy after the upgrade").isFalse();
    assertThat(service(Map.of("claimAmount", new Range(null, 900.0)), missing).policyChanged(old)).as("tighter").isTrue();
    assertThat(service(limits, Map.of("claimAmount", 200, "claimType", "OTHER")).policyChanged(old)).isTrue();
    assertThat(service(limits, Map.of("claimType", "OTHER")).policyChanged(old)).isTrue();
  }

  private ChallengerService service(Map<String, Range> limits, Map<String, Object> whenMissing) {
    UnderstudyProperties plain = Fixtures.properties();
    TaskPolicy policy = plain.tasks().getFirst();
    TaskPolicy changed = new TaskPolicy(policy.processId(), policy.elementId(), policy.inputs(), policy.outcome(),
        policy.peopleOnly(), limits, policy.readings(), whenMissing, policy.tenantId(), null, null);
    return new ChallengerService(new ChallengerRepository(database.jdbc(), database.json()), predictions, observations,
        new UnderstudyProperties(plain.workers(), List.of(changed), plain.learning(), plain.graduation(), plain.reader(),
            plain.git(), null), Fixtures.metrics(registry));
  }

  private ChallengerService service(Instant learnFrom) {
    UnderstudyProperties plain = Fixtures.properties();
    TaskPolicy policy = plain.tasks().getFirst();
    TaskPolicy since = new TaskPolicy(policy.processId(), policy.elementId(), policy.inputs(), policy.outcome(),
        policy.peopleOnly(), policy.limits(), policy.readings(), policy.whenMissing(), policy.tenantId(), learnFrom, null);
    return new ChallengerService(new ChallengerRepository(database.jdbc(), database.json()), predictions, observations,
        new UnderstudyProperties(plain.workers(), List.of(since), plain.learning(), plain.graduation(), plain.reader(),
            plain.git(), null), Fixtures.metrics(registry));
  }

  private void disagreement(Challenger challenger, long key, String person) {
    Map<String, Object> inputs = Map.of("claimAmount", 500, "claimType", "GLASS");
    observations.decide(
        new TaskEvent(Lifecycle.COMPLETING, TASK, key, 7L, person, inputs, Instant.ofEpochSecond(1_800_000_000L + key)),
        inputs, REVIEW);
    shadowDecisions(challenger, key, 1, REVIEW);
  }

  @Test
  void demotingATaskWithoutChallengerIsNotFound() {
    assertThatThrownBy(() -> challengers.demote(TASK, "manual")).isInstanceOf(NotFoundException.class);
  }

  /**
   * Challenger services of two replicas, each with its own connection and transaction. Both read
   * the task's challengers, then meet, then write: the interleaving that would let two trainings
   * both succeed if only the replicas' own checks guarded them.
   */
  private Queue<ChallengerService> replicaServices(Replicas replicas) {
    return new ConcurrentLinkedQueue<>(List.of(replicaService(replicas), replicaService(replicas)));
  }

  private ChallengerService replicaService(Replicas replicas) {
    ObservationRepository meetingObservations = new ObservationRepository(replicas.jdbc(), database.json()) {
      @Override
      public List<Example> decidedExamples(TaskRef task, Instant from, int limit) {
        replicas.meet();
        return super.decidedExamples(task, from, limit);
      }
    };
    return new ChallengerService(
        new ChallengerRepository(replicas.jdbc(), database.json()),
        new PredictionRepository(replicas.jdbc(), database.json()),
        meetingObservations,
        Fixtures.properties(),
        Fixtures.metrics());
  }

  private List<String> challengerRows() {
    return database.jdbc().sql("SELECT version || ' ' || status FROM challenger ORDER BY version")
        .query(String.class).list();
  }

  private long statusChangeCount() {
    return database.jdbc().sql("SELECT COUNT(*) FROM challenger_status_change").query(Long.class).single();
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

  @Test
  void learnsSeveralVariablesAsOneDecisionAndNoticesWhenThePolicyNamesOthers() {
    for (int i = 0; i < 40; i++) {
      boolean small = i % 2 == 0;
      decide(i, small ? 300 : 5000,
          small ? "{\"tier\":\"A\",\"triageDecision\":\"APPROVE\"}" : "{\"tier\":null,\"triageDecision\":\"REJECT\"}");
    }
    ChallengerService several = service(List.of("REJECT"), "triageDecision", "tier");

    Challenger trained = several.train(TASK);

    assertThat(trained.tree().predict(Map.of("claimAmount", 300, "claimType", "GLASS")))
        .get().extracting(Verdict::label).isEqualTo("{\"tier\":\"A\",\"triageDecision\":\"APPROVE\"}");
    assertThat(several.outcomesChanged(trained)).isFalse();
    assertThat(challengers.outcomesChanged(trained)).isTrue();
    assertThat(challengers.readiness(trained).blockers())
        .contains("the outcome variables changed since training; train a new challenger");
    assertThatThrownBy(() -> challengers.train(TASK)).isInstanceOf(ConflictException.class).hasMessageContaining("has 0 decided");
  }

  @Test
  void reservesADecisionForPeopleWhateverItsTypeAndWhicheverVariableHoldsIt() {
    for (String[] decision : new String[][] {
        {"false", "true"}, {"{\"approved\":false,\"tier\":null}", "{\"approved\":true,\"tier\":\"A\"}"}}) {
      boolean several = decision[0].startsWith("{");
      ChallengerService service = several ? service(List.of("false"), "approved", "tier") : service(List.of("false"), "approved");
      long first = several ? 1000 : 0;
      for (int i = 0; i < 40; i++) {
        decide(first + i, i % 2 == 0 ? 300 : 5000, decision[i % 2]);
      }
      Challenger trained = service.train(TASK);
      for (int i = 0; i < 40; i++) {
        long key = first + 100 + i;
        Verdict verdict = trained.tree().predict(Map.of("claimAmount", i % 2 == 0 ? 300 : 5000, "claimType", "GLASS")).orElseThrow();
        predictions.save(key, trained.id(), Optional.of(new Verdict(verdict.label(), 0.95, verdict.ruleId())));
        predictions.score(key, decision[i % 2]);
      }
      assertThat(trained.tree().leaves()).hasSize(2);
      service.ruleEvidence(trained).forEach(rule -> {
        String label = trained.tree().leaves().stream().filter(leaf -> leaf.ruleId().equals(rule.ruleId())).findFirst().orElseThrow().label();
        assertThat(rule.automated()).isEqualTo(label.equals(decision[1]));
      });
    }
  }

  private ChallengerService service(List<String> peopleOnly, String... outcomes) {
    UnderstudyProperties plain = Fixtures.properties();
    TaskPolicy policy = plain.tasks().getFirst();
    TaskPolicy changed = new TaskPolicy(policy.processId(), policy.elementId(), policy.inputs(), null, peopleOnly,
        policy.limits(), policy.readings(), policy.whenMissing(), policy.tenantId(), null, List.of(outcomes));
    return new ChallengerService(new ChallengerRepository(database.jdbc(), database.json()), predictions, observations,
        new UnderstudyProperties(plain.workers(), List.of(changed), plain.learning(), plain.graduation(), plain.reader(),
            plain.git(), null), Fixtures.metrics(registry));
  }

  private void decide(long key, int amount, String outcome) {
    Map<String, Object> inputs = Map.of("claimAmount", amount, "claimType", "GLASS");
    observations.decide(new TaskEvent(
        Lifecycle.COMPLETING, TASK, key, 7L, "dana", inputs, Instant.ofEpochSecond(1_700_000_000L + key)), inputs, outcome);
  }
}
