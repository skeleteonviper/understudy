package dev.understudy.routing;

import static dev.understudy.support.Fixtures.TASK;
import static org.assertj.core.api.Assertions.assertThat;

import dev.understudy.support.TestDatabase;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class RoutingRepositoryTest {

  private final TestDatabase database = new TestDatabase();
  private final RoutingRepository routings = new RoutingRepository(database.jdbc());

  @AfterEach
  void close() {
    database.close();
  }

  @Test
  void countsEveryRouteIncludingThoseNeverTaken() {
    assertThat(routings.counts(TASK)).isEqualTo(Map.of(Route.AUTO, 0L, Route.HUMAN, 0L));

    routings.insert(TASK, 1, 7L, new RouteDecision(RouteCause.CONFIDENT, "confident, rule R1", 0.95));
    routings.insert(TASK, 1, 8L, new RouteDecision(RouteCause.CONFIDENT, "confident, rule R1", 0.95));
    routings.insert(TASK, 1, 9L, new RouteDecision(RouteCause.NO_RESULT, "no challenger result " + "x".repeat(300), null));

    assertThat(routings.counts(TASK)).isEqualTo(Map.of(Route.AUTO, 2L, Route.HUMAN, 1L));
  }
}
