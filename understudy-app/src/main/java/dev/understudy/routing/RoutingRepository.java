package dev.understudy.routing;

import dev.understudy.domain.TaskRef;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Stores every routing decision of graduated tasks. */
@Repository
public class RoutingRepository {

  /** Width of the reason column; longer reasons are cut so an audit row is never lost. */
  private static final int MAX_REASON_LENGTH = 255;

  private final JdbcClient jdbc;

  public RoutingRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public void insert(TaskRef task, int challengerVersion, long processInstanceKey, long jobKey, RouteDecision decision) {
    jdbc.sql("""
            INSERT INTO routing (task_ref, challenger_version, process_instance_key, job_key, route, reason, confidence, created_at)
            VALUES (:task, :version, :instance, :job, :route, :reason, :confidence, :at)""")
        .param("task", task.toString())
        .param("version", challengerVersion)
        .param("instance", processInstanceKey)
        .param("job", jobKey)
        .param("route", decision.route().name())
        .param("reason", truncate(decision.reason()))
        .param("confidence", decision.confidence())
        .param("at", Timestamp.from(Instant.now()))
        .update();
  }

  public Optional<Route> routeOf(long jobKey) {
    return jdbc.sql("SELECT route FROM routing WHERE job_key = :job").param("job", jobKey)
        .query(String.class).optional().map(Route::valueOf);
  }

  public boolean routedSince(TaskRef task, int challengerVersion, Instant since) {
    return jdbc.sql("""
            SELECT 1 FROM routing
            WHERE task_ref = :task AND challenger_version = :version AND created_at >= :since LIMIT 1""")
        .param("task", task.toString())
        .param("version", challengerVersion)
        .param("since", Timestamp.from(since))
        .query(Integer.class)
        .optional()
        .isPresent();
  }

  private static String truncate(String reason) {
    return reason.length() <= MAX_REASON_LENGTH ? reason : reason.substring(0, MAX_REASON_LENGTH);
  }

  /** How many cases of a task went each way; every route is present, zero if never taken. */
  public Map<Route, Long> counts(TaskRef task) {
    Map<Route, Long> counts = new EnumMap<>(Route.class);
    for (Route route : Route.values()) {
      counts.put(route, 0L);
    }
    jdbc.sql("SELECT route, COUNT(*) AS total FROM routing WHERE task_ref = :task GROUP BY route")
        .param("task", task.toString())
        .query(row -> {
          counts.put(Route.valueOf(row.getString("route")), row.getLong("total"));
        });
    return Collections.unmodifiableMap(counts);
  }
}
