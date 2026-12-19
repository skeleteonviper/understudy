package dev.understudy.routing;

import static dev.understudy.support.Fixtures.TASK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.understudy.challenger.ChallengerService;
import dev.understudy.challenger.ChallengerStatus;
import dev.understudy.support.Fixtures;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.random.RandomGenerator;
import org.junit.jupiter.api.Test;

class RoutingServiceTest {

  private static final long INSTANCE = 7L;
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

    RouteDecision decision = routing.route(TASK, 1, INSTANCE, CONFIDENT);

    assertThat(decision).isEqualTo(new RouteDecision(RouteCause.CONFIDENT, "confident, rule R1", 0.95));
    verify(routings).insert(TASK, 1, INSTANCE, decision);
    assertThat(routes("auto", "confident")).isEqualTo(1);
  }

  @Test
  void sendsTheAuditSampleToPeople() {
    current(1, ChallengerStatus.GRADUATED);
    when(random.nextDouble()).thenReturn(0.01);

    assertThat(routing.route(TASK, 1, INSTANCE, CONFIDENT))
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
    abstained.put("rule", "missing input: claimAmount");
    assertHuman(1, abstained, RouteCause.ABSTAINED, "challenger abstained: missing input: claimAmount");
    assertHuman(1, Map.of("decision", "REVIEW", "confidence", 0.6, "rule", "R2"),
        RouteCause.LOW_CONFIDENCE, "confidence below 0.9");
    assertHuman(1, Map.of("decision", "REVIEW", "rule", "R2"), RouteCause.LOW_CONFIDENCE, "confidence below 0.9");
  }

  private void current(int version, ChallengerStatus status) {
    when(challengers.current(TASK)).thenReturn(Optional.of(Fixtures.challenger(version, status)));
  }

  private void assertHuman(int version, Object result, RouteCause cause, String reason) {
    String causeTag = cause.name().toLowerCase(Locale.ROOT);
    double routedBefore = routes("human", causeTag);

    RouteDecision decision = routing.route(TASK, version, INSTANCE, result);
    assertThat(decision.route()).isEqualTo(Route.HUMAN);
    assertThat(decision.cause()).isEqualTo(cause);
    assertThat(decision.reason()).isEqualTo(reason);
    verify(routings).insert(TASK, version, INSTANCE, decision);
    assertThat(routes("human", causeTag)).isEqualTo(routedBefore + 1);
  }

  private double routes(String route, String cause) {
    Counter counter = registry.find("understudy.routes")
        .tags("process", "claim-triage", "element", "triage-claim", "route", route, "cause", cause)
        .counter();
    return counter == null ? 0 : counter.count();
  }
}
