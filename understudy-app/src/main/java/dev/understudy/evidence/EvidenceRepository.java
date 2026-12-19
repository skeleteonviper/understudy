package dev.understudy.evidence;

import dev.understudy.domain.TaskRef;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads the complete record of one challenger for an evidence pack. A challenger can have a
 * prediction for every task people decided over months, so rows are handed to a consumer one at a
 * time and fetched in batches, never collected in memory.
 */
@Repository
public class EvidenceRepository {

  /** Rows per round trip; inside a transaction PostgreSQL then streams through a cursor. */
  private static final int FETCH_SIZE = 500;

  private final JdbcClient jdbc;
  private final JsonMapper json;

  public EvidenceRepository(DataSource dataSource, JsonMapper json) {
    JdbcTemplate template = new JdbcTemplate(dataSource);
    template.setFetchSize(FETCH_SIZE);
    this.jdbc = JdbcClient.create(template);
    this.json = json;
  }

  /**
   * One shadow or audit prediction and what the person decided. Decisions are JSON values (the
   * stored literals), so {@code "APPROVE"}, {@code 2500} and {@code true} keep their types.
   *
   * @param inputs the allow-listed inputs the challenger saw
   * @param predicted the challenger's decision; null when it abstained
   * @param ruleId the rule that decided; null when it abstained
   * @param taskStatus {@code OPEN}, {@code DECIDED} or {@code CANCELED}
   * @param humanDecision what the person decided; null until decided
   * @param agreed whether they matched; null for abstentions and undecided tasks
   */
  public record Prediction(
      long userTaskKey,
      Long processInstanceKey,
      Instant predictedAt,
      JsonNode inputs,
      JsonNode predicted,
      double confidence,
      String ruleId,
      String taskStatus,
      JsonNode humanDecision,
      String decidedBy,
      Instant decidedAt,
      Boolean agreed,
      String review,
      String reviewNote,
      String reviewedBy,
      Instant reviewedAt) {}

  /** One case of a graduated process and where it went. */
  public record Routing(long processInstanceKey, String route, String reason, Double confidence, Instant routedAt) {}

  /** One status change; {@code fromStatus} is null for the training that created the challenger. */
  public record StatusChange(String fromStatus, String status, String reason, Instant changedAt, String changedBy) {}

  /** Every prediction of the challenger, oldest first; only those the person decided otherwise if asked. */
  public void predictions(long challengerId, boolean disagreementsOnly, Consumer<? super Prediction> sink) {
    jdbc.sql("""
            SELECT p.user_task_key, o.process_instance_key, p.created_at, o.inputs, p.predicted, p.confidence, p.rule_id,
                   o.status, o.outcome, o.decided_by, o.closed_at, p.agreed,
                   p.review, p.review_note, p.reviewed_by, p.reviewed_at
            FROM prediction p LEFT JOIN observation o ON o.user_task_key = p.user_task_key
            WHERE p.challenger_id = :challenger%s
            ORDER BY p.created_at, p.user_task_key""".formatted(disagreementsOnly ? " AND p.agreed = FALSE" : ""))
        .param("challenger", challengerId)
        .query(row -> {
          boolean decided = "DECIDED".equals(row.getString("status"));
          sink.accept(new Prediction(
              row.getLong("user_task_key"),
              row.getObject("process_instance_key", Long.class),
              instant(row, "created_at"),
              jsonValue(row.getString("inputs")),
              jsonValue(row.getString("predicted")),
              row.getDouble("confidence"),
              row.getString("rule_id"),
              row.getString("status"),
              jsonValue(row.getString("outcome")),
              row.getString("decided_by"),
              decided ? instant(row, "closed_at") : null,
              row.getObject("agreed", Boolean.class),
              row.getString("review"),
              row.getString("review_note"),
              row.getString("reviewed_by"),
              instant(row, "reviewed_at")));
        });
  }

  /** The routing audit trail of cases of processes built from this challenger version, oldest first. */
  public void routings(TaskRef task, int challengerVersion, Consumer<? super Routing> sink) {
    jdbc.sql("""
            SELECT process_instance_key, route, reason, confidence, created_at FROM routing
            WHERE task_ref = :task AND challenger_version = :version
            ORDER BY created_at, id""")
        .param("task", task.toString())
        .param("version", challengerVersion)
        .query(row -> {
          sink.accept(new Routing(
              row.getLong("process_instance_key"),
              row.getString("route"),
              row.getString("reason"),
              row.getObject("confidence", Double.class),
              instant(row, "created_at")));
        });
  }

  /** Every status the challenger has had, in order. */
  public void statusChanges(long challengerId, Consumer<? super StatusChange> sink) {
    jdbc.sql("""
            SELECT from_status, status, reason, changed_at, changed_by FROM challenger_status_change
            WHERE challenger_id = :challenger ORDER BY id""")
        .param("challenger", challengerId)
        .query(row -> {
          sink.accept(new StatusChange(
              row.getString("from_status"), row.getString("status"), row.getString("reason"), instant(row, "changed_at"),
              row.getString("changed_by")));
        });
  }

  private JsonNode jsonValue(String text) {
    return text == null ? null : json.readTree(text);
  }

  private static Instant instant(ResultSet row, String column) throws SQLException {
    Timestamp timestamp = row.getTimestamp(column);
    return timestamp == null ? null : timestamp.toInstant();
  }
}
