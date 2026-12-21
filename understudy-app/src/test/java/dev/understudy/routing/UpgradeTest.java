package dev.understudy.routing;

import static dev.understudy.support.Fixtures.TASK;
import static org.assertj.core.api.Assertions.assertThat;

import dev.understudy.capture.ObservationRepository;
import dev.understudy.challenger.Challenger;
import dev.understudy.challenger.ChallengerRepository;
import dev.understudy.challenger.ChallengerService;
import dev.understudy.challenger.PredictionRepository;
import dev.understudy.graduation.GraduationFileRepository;
import dev.understudy.learning.Backtest;
import dev.understudy.support.Fixtures;
import dev.understudy.support.TestDatabase;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** A decision that was graduated before an upgrade goes on deciding after it, with everything stored for it. */
class UpgradeTest {

  @Test
  void aGraduatedChallengerFromVersion04KeepsDeciding() {
    try (TestDatabase database = new TestDatabase("5")) {
      database.jdbc().sql("""
              INSERT INTO challenger (task_ref, version, status, model, backtest, created_at, status_changed_at, approved_process)
              VALUES (:task, 1, 'GRADUATED', :model, :backtest, TIMESTAMP WITH TIME ZONE '2026-01-01 00:00:00+00',
                TIMESTAMP WITH TIME ZONE '2026-01-02 00:00:00+00', '{}')""")
          .param("task", TASK.toString())
          .param("model", database.json().writeValueAsString(Fixtures.tree()))
          .param("backtest", database.json().writeValueAsString(new Backtest(40, 10, 0.9, 0.8, 1)))
          .update();
      database.jdbc().sql("""
              INSERT INTO graduation_file (task_ref, challenger_version, file_name, content, created_at)
              VALUES (:task, 1, 'child.bpmn', 'as deployed', TIMESTAMP WITH TIME ZONE '2026-01-02 00:00:00+00')""")
          .param("task", TASK.toString()).update();
      database.jdbc().sql("""
              INSERT INTO prediction (user_task_key, challenger_id, predicted, confidence, rule_id, agreed, created_at, scored_at)
              SELECT n.x, c.id, '"APPROVE"', 0.95, 'R1', TRUE, c.created_at, c.created_at
              FROM challenger c, (VALUES (1), (2), (3), (4), (5), (6), (7), (8), (9), (10), (11), (12), (13), (14), (15),
                (16), (17), (18), (19), (20)) AS n (x)""").update();

      database.upgrade();

      ChallengerRepository rows = new ChallengerRepository(database.jdbc(), database.json());
      ChallengerService challengers = new ChallengerService(rows,
          new PredictionRepository(database.jdbc(), database.json()),
          new ObservationRepository(database.jdbc(), database.json()), Fixtures.properties(), Fixtures.metrics());
      Challenger challenger = challengers.current(TASK).orElseThrow();
      assertThat(rows.processCheckedAt(challenger)).as("the clock starts at the upgrade").isPresent();

      GraduationFileRepository files = new GraduationFileRepository(database.jdbc());
      files.save(TASK, 1, Map.of("child.bpmn", "generated again"));
      assertThat(files.everStored(TASK, "child.bpmn")).containsExactly("as deployed", "generated again");

      RoutingService routing = new RoutingService(challengers, new RoutingRepository(database.jdbc()), Fixtures.properties(),
          Fixtures.metrics(), new Random() {
            @Override
            public double nextDouble() {
              return 0.99;
            }
          });
      assertThat(routing.route(TASK, 1, 7L, 7L, Map.of("decision", "APPROVE", "confidence", 0.95, "rule", "R1"),
          Map.of("claimAmount", 240)).cause())
          .isEqualTo(RouteCause.CONFIDENT);
    }
  }
}
