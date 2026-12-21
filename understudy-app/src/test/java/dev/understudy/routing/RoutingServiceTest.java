package dev.understudy.routing;

import static dev.understudy.support.Fixtures.TASK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.understudy.challenger.Challenger;
import dev.understudy.challenger.ChallengerService;
import dev.understudy.challenger.ChallengerStatus;
import dev.understudy.challenger.RuleEvidence;
import dev.understudy.domain.TaskRef;
import dev.understudy.support.Fixtures;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.random.RandomGenerator;
import org.junit.jupiter.api.Test;

class RoutingServiceTest {

  private static final long INSTANCE = 7L;
  private static final long JOB = 70L;
  private static final Map<String, Object> SMALL_CLAIM = Map.of("claimAmount", 240);
  private static final Map<String, Object> CONFIDENT = Map.of("decision", "APPROVE", "confidence", 0.95, "rule", "R1");

  private final ChallengerService challengers = mock(ChallengerService.class);
  private final RoutingRepository routings = mock(RoutingRepository.class);
  private final RandomGenerator random = mock(RandomGenerator.class);
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final RoutingService routing =
      new RoutingService(challengers, routings, Fixtures.properties(), Fixtures.metrics(registry), random);

  @Test
  void automatesAConfidentDecisionOfTheGraduatedVersionOutsideTheAuditSample() {
    current(1, ChallengerStatus.GRADUATED);
    when(random.nextDouble()).thenReturn(0.5);

    RouteDecision decision = routing.route(TASK, 1, INSTANCE, JOB, CONFIDENT, SMALL_CLAIM);

    assertThat(decision).isEqualTo(new RouteDecision(RouteCause.CONFIDENT, "confident, rule R1", 0.95));
    verify(routings).insert(TASK, 1, INSTANCE, JOB, decision);
    assertThat(routes("auto", "confident")).isEqualTo(1);
  }

  @Test
  void sendsTheAuditSampleToPeople() {
    current(1, ChallengerStatus.GRADUATED);
    when(random.nextDouble()).thenReturn(0.01);

    assertThat(routing.route(TASK, 1, INSTANCE, JOB, CONFIDENT, SMALL_CLAIM))
        .isEqualTo(new RouteDecision(RouteCause.AUDIT_SAMPLE, "audit sample", 0.95));
  }

  @Test
  void sendsEverythingToPeopleWithoutAGraduatedChallengerOfTheSameVersion() {
    assertHuman(1, CONFIDENT, RouteCause.NO_CHALLENGER, "no challenger");

    current(1, ChallengerStatus.DEMOTED);
    assertHuman(1, CONFIDENT, RouteCause.NOT_GRADUATED, "challenger v1 is DEMOTED");

    current(2, ChallengerStatus.GRADUATED);
    assertHuman(1, CONFIDENT, RouteCause.STALE_PROCESS, "process built from v1, current challenger is v2");
  }

  @Test
  void sendsUnsureOrMissingResultsToPeople() {
    current(1, ChallengerStatus.GRADUATED);

    assertHuman(1, null, RouteCause.NO_RESULT, "no challenger result");
    Map<String, Object> abstained = new HashMap<>();
    abstained.put("decision", null);
    abstained.put("confidence", 0);
    abstained.put("rule", "missing or unfamiliar input: claimAmount");
    assertHuman(1, abstained, RouteCause.ABSTAINED, "challenger abstained: missing or unfamiliar input: claimAmount");
    assertHuman(1, Map.of("decision", "REVIEW", "confidence", 0.6, "rule", "R2"),
        RouteCause.LOW_CONFIDENCE, "confidence below 0.9");
    assertHuman(1, Map.of("decision", "REVIEW", "rule", "R2"), RouteCause.LOW_CONFIDENCE, "confidence below 0.9");
  }

  @Test
  void sendsACaseToPeopleWhenItsRuleMayNotDecideOnItsOwn() {
    Challenger challenger = current(1, ChallengerStatus.GRADUATED);
    when(challengers.ruleEvidence(challenger)).thenReturn(List.of(new RuleEvidence("R1", 5, 5, false)));
    assertHuman(1, CONFIDENT, RouteCause.RULE_NOT_ALLOWED, "rule R1 may not decide on its own");

    when(challengers.ruleEvidence(challenger)).thenReturn(List.of(new RuleEvidence("R2", 90, 90, true)));
    assertThat(routing.route(TASK, 1, INSTANCE, JOB, CONFIDENT, SMALL_CLAIM).cause()).isEqualTo(RouteCause.RULE_NOT_ALLOWED);
  }

  @Test
  void sendsEverythingToPeopleWhileTheProcessIsUnconfirmedOrLearningRestarted() {
    Challenger graduated = Fixtures.challenger(1, ChallengerStatus.GRADUATED);
    when(challengers.current(TASK)).thenReturn(Optional.of(new Challenger(
        1, TASK, 1, graduated.status(), null, graduated.tree(), graduated.backtest(), null, graduated.createdAt(),
        graduated.statusChangedAt(), null, new Challenger.Pause(4, "process version 4 differs"), null)));
    assertHuman(1, CONFIDENT, RouteCause.PROCESS_CHANGED, "process version 4 differs");

    Challenger outdated = current(1, ChallengerStatus.GRADUATED);
    when(challengers.learningRestarted(outdated)).thenReturn(true);
    assertHuman(1, CONFIDENT, RouteCause.LEARNING_RESTARTED, "learn-from changed since training");
  }

  private Challenger current(int version, ChallengerStatus status) {
    Challenger challenger = Fixtures.challenger(version, status);
    when(challengers.current(TASK)).thenReturn(Optional.of(challenger));
    when(challengers.ruleEvidence(challenger)).thenReturn(List.of(new RuleEvidence("R1", 50, 50, true)));
    return challenger;
  }

  private void assertHuman(int version, Object result, RouteCause cause, String reason) {
    String causeTag = cause.name().toLowerCase(Locale.ROOT);
    double routedBefore = routes("human", causeTag);

    RouteDecision decision = routing.route(TASK, version, INSTANCE, JOB, result, SMALL_CLAIM);
    assertThat(decision.route()).isEqualTo(Route.HUMAN);
    assertThat(decision.cause()).isEqualTo(cause);
    assertThat(decision.reason()).isEqualTo(reason);
    verify(routings).insert(TASK, version, INSTANCE, JOB, decision);
    assertThat(routes("human", causeTag)).isEqualTo(routedBefore + 1);
  }

  private double routes(String route, String cause) {
    Counter counter = registry.find("understudy.routes")
        .tags("process", "claim-triage", "element", "triage-claim", "route", route, "cause", cause)
        .counter();
    return counter == null ? 0 : counter.count();
  }

  @Test
  void sendsACaseToPeopleWhenTheResultIsNotWhatTheNamedRuleLearned() {
    current(1, ChallengerStatus.GRADUATED);
    when(random.nextDouble()).thenReturn(0.5);

    assertHuman(1, Map.of("decision", "REVIEW", "confidence", 0.95, "rule", "R1"),
        RouteCause.RESULT_CHANGED, "the decision table's result is not what the challenger decides");
    assertThat(routing.route(TASK, 1, INSTANCE, JOB, CONFIDENT, Map.of("claimAmount", 5000)).cause())
        .as("an edited table gives a large claim the answer of the rule for small ones").isEqualTo(RouteCause.RESULT_CHANGED);
    assertThat(routing.route(TASK, 1, INSTANCE, JOB, CONFIDENT, Map.of()).cause()).isEqualTo(RouteCause.RESULT_CHANGED);
  }

  @Test
  void sendsEveryCaseToPeopleWhenTheTaskIsNoLongerConfigured() {
    TaskRef removed = new TaskRef("claim-triage", "mistyped-in-the-settings");
    when(challengers.current(removed)).thenReturn(Optional.of(Fixtures.challenger(1, ChallengerStatus.GRADUATED)));

    assertThat(routing.route(removed, 1, INSTANCE, JOB, CONFIDENT, SMALL_CLAIM).cause()).isEqualTo(RouteCause.NO_POLICY);
  }

  @Test
  void sendsEveryCaseToPeopleWhenThePolicyIsAnotherOneThanItWasTrainedWith() {
    Challenger challenger = current(1, ChallengerStatus.GRADUATED);
    when(challengers.policyChanged(challenger)).thenReturn(true);

    assertHuman(1, CONFIDENT, RouteCause.POLICY_CHANGED,
        "the policy's inputs, outcome, limits or when-missing changed since training");
  }

  @Test
  void sendsEveryCaseToPeopleWhenTheDecisionIsMadeOfOtherVariablesThanItLearned() {
    Challenger challenger = current(1, ChallengerStatus.GRADUATED);
    when(challengers.outcomesChanged(challenger)).thenReturn(true);

    assertHuman(1, CONFIDENT, RouteCause.OUTCOMES_CHANGED, "the outcome variables changed since training");
  }
}
