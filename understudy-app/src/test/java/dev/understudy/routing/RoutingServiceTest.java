package dev.understudy.routing;

import static dev.understudy.support.Fixtures.TASK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.understudy.challenger.ChallengerService;
import dev.understudy.challenger.ChallengerStatus;
import dev.understudy.support.Fixtures;
import java.util.HashMap;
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
  private final RoutingService routing = new RoutingService(challengers, routings, Fixtures.properties(), random);

  @Test
  void automatesAConfidentDecisionOfTheGraduatedVersionOutsideTheAuditSample() {
    current(1, ChallengerStatus.GRADUATED);
    when(random.nextDouble()).thenReturn(0.5);

    RouteDecision decision = routing.route(TASK, 1, INSTANCE, CONFIDENT);

    assertThat(decision).isEqualTo(new RouteDecision(Route.AUTO, "confident, rule R1", 0.95));
    verify(routings).insert(TASK, 1, INSTANCE, decision);
  }

  @Test
  void sendsTheAuditSampleToPeople() {
    current(1, ChallengerStatus.GRADUATED);
    when(random.nextDouble()).thenReturn(0.01);

    assertThat(routing.route(TASK, 1, INSTANCE, CONFIDENT))
        .isEqualTo(new RouteDecision(Route.HUMAN, "audit sample", 0.95));
  }

  @Test
  void sendsEverythingToPeopleWithoutAGraduatedChallengerOfTheSameVersion() {
    assertHuman(1, CONFIDENT, "no challenger");

    current(1, ChallengerStatus.DEMOTED);
    assertHuman(1, CONFIDENT, "challenger v1 is DEMOTED");

    current(2, ChallengerStatus.GRADUATED);
    assertHuman(1, CONFIDENT, "process built from v1, current challenger is v2");
  }

  @Test
  void sendsUnsureOrMissingResultsToPeople() {
    current(1, ChallengerStatus.GRADUATED);

    assertHuman(1, null, "no challenger result");
    Map<String, Object> abstained = new HashMap<>();
    abstained.put("decision", null);
    abstained.put("confidence", 0);
    abstained.put("rule", "missing input: claimAmount");
    assertHuman(1, abstained, "challenger abstained: missing input: claimAmount");
    assertHuman(1, Map.of("decision", "REVIEW", "confidence", 0.6, "rule", "R2"), "confidence below 0.9");
    assertHuman(1, Map.of("decision", "REVIEW", "rule", "R2"), "confidence below 0.9");
  }

  private void current(int version, ChallengerStatus status) {
    when(challengers.current(TASK)).thenReturn(Optional.of(Fixtures.challenger(version, status)));
  }

  private void assertHuman(int version, Object result, String reason) {
    RouteDecision decision = routing.route(TASK, version, INSTANCE, result);
    assertThat(decision.route()).isEqualTo(Route.HUMAN);
    assertThat(decision.reason()).isEqualTo(reason);
    verify(routings).insert(TASK, version, INSTANCE, decision);
  }
}
