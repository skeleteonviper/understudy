package dev.understudy.capture;

import dev.understudy.domain.TaskRef;
import dev.understudy.learning.Example;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Stores observed user tasks. Every write is idempotent, because listener jobs can be redelivered. */
@Repository
public class ObservationRepository {

  private static final TypeReference<Map<String, Object>> INPUTS = new TypeReference<>() {};

  private final JdbcClient jdbc;
  private final JsonMapper json;

  public ObservationRepository(JdbcClient jdbc, JsonMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  /**
   * Records a newly created task. Returns false when it was already recorded. A redelivered job may
   * run on another node at the same time; the duplicate insert then does nothing instead of failing,
   * which on PostgreSQL would abort the whole capture transaction.
   */
  public boolean open(TaskEvent event, Map<String, Object> inputs) {
    return jdbc.sql("""
            INSERT INTO observation (user_task_key, task_ref, process_instance_key, status, inputs, created_at)
            VALUES (:key, :task, :instance, 'OPEN', :inputs, :at)
            ON CONFLICT DO NOTHING""")
        .param("key", event.userTaskKey())
        .param("task", event.task().toString())
        .param("instance", event.processInstanceKey())
        .param("inputs", inputs.isEmpty() ? null : json.writeValueAsString(inputs))
        .param("at", Timestamp.from(event.occurredAt()))
        .update() == 1;
  }

  /**
   * Records the person's decision. When the task was created before Understudy was running, there
   * is no open row yet: it is then recorded from the completion event alone.
   */
  public void decide(TaskEvent event, Map<String, Object> inputs, String outcome) {
    int updated = jdbc.sql("""
            UPDATE observation SET status = 'DECIDED', outcome = :outcome, decided_by = :by, closed_at = :at
            WHERE user_task_key = :key AND status = 'OPEN'""")
        .param("outcome", outcome)
        .param("by", event.actor())
        .param("at", Timestamp.from(event.occurredAt()))
        .param("key", event.userTaskKey())
        .update();
    if (updated == 0 && open(event, inputs)) {
      decide(event, inputs, outcome);
    }
  }

  /** @param outcome the person's decision, or null when there is none (yet) */
  public record Observed(Map<String, Object> inputs, String outcome) {}

  /** Adds inputs read from text and returns the observation; its row stays locked until the transaction ends. */
  public Observed addInputs(long userTaskKey, Map<String, String> answers) {
    Observed stored = jdbc.sql("SELECT inputs, outcome FROM observation WHERE user_task_key = :key FOR UPDATE")
        .param("key", userTaskKey)
        .query((row, index) -> new Observed(
            row.getString("inputs") == null ? Map.of() : json.readValue(row.getString("inputs"), INPUTS),
            row.getString("outcome")))
        .single();
    Map<String, Object> inputs = new LinkedHashMap<>(stored.inputs());
    inputs.putAll(answers);
    jdbc.sql("UPDATE observation SET inputs = :inputs WHERE user_task_key = :key")
        .param("inputs", inputs.isEmpty() ? null : json.writeValueAsString(inputs))
        .param("key", userTaskKey)
        .update();
    return new Observed(inputs, stored.outcome());
  }

  public void cancel(TaskEvent event) {
    jdbc.sql("""
            UPDATE observation SET status = 'CANCELED', closed_at = :at
            WHERE user_task_key = :key AND status = 'OPEN'""")
        .param("at", Timestamp.from(event.occurredAt()))
        .param("key", event.userTaskKey())
        .update();
  }

  /**
   * The newest past decisions with inputs and outcome, oldest first: the training data for a challenger.
   *
   * @param from only tasks created at or after it count, or null for all
   * @param limit how many at most, so a task with millions of decisions still fits in memory
   */
  public List<Example> decidedExamples(TaskRef task, Instant from, int limit) {
    return jdbc.sql("""
            SELECT inputs, outcome FROM observation
            WHERE task_ref = :task AND status = 'DECIDED' AND inputs IS NOT NULL AND outcome IS NOT NULL AND created_at >= :from
            ORDER BY closed_at DESC, user_task_key DESC LIMIT :limit""")
        .param("task", task.toString())
        .param("limit", limit)
        .param("from", Timestamp.from(from == null ? Instant.EPOCH : from))
        .query((row, index) -> new Example(json.readValue(row.getString("inputs"), INPUTS), row.getString("outcome")))
        .list()
        .reversed();
  }

  /**
   * Forgets the inputs and the person of tasks closed before the given time. The rows, their decisions and their times
   * stay, so volumes and handling times do not change, and so does everything a challenger that is not retired was
   * checked against, because its evidence must stay complete.
   *
   * @return how many tasks were blanked
   */
  public int forgetClosedBefore(Instant cutoff) {
    return jdbc.sql("""
            UPDATE observation SET inputs = NULL, decided_by = NULL
            WHERE status <> 'OPEN' AND closed_at < :cutoff AND (inputs IS NOT NULL OR decided_by IS NOT NULL)
              AND NOT EXISTS (
                SELECT 1 FROM prediction p JOIN challenger c ON c.id = p.challenger_id
                WHERE p.user_task_key = observation.user_task_key AND c.status <> 'RETIRED')""")
        .param("cutoff", Timestamp.from(cutoff))
        .update();
  }

  public long countDecided(TaskRef task, Instant from) {
    return jdbc.sql("""
            SELECT COUNT(*) FROM observation
            WHERE task_ref = :task AND status = 'DECIDED' AND inputs IS NOT NULL AND outcome IS NOT NULL AND created_at >= :from""")
        .param("task", task.toString())
        .param("from", Timestamp.from(from == null ? Instant.EPOCH : from))
        .query(Long.class)
        .single();
  }

  /** Task counts by status for every task ever seen. */
  public Map<TaskRef, Volume> volumes() {
    Map<TaskRef, Volume> volumes = new HashMap<>();
    jdbc.sql("SELECT task_ref, status, COUNT(*) AS total FROM observation GROUP BY task_ref, status")
        .query(row -> {
          TaskRef task = TaskRef.parse(row.getString("task_ref"));
          volumes.merge(task, Volume.of(row.getString("status"), row.getLong("total")), Volume::plus);
        });
    return volumes;
  }

  /** How long people took on their most recent decisions for this task. */
  public List<Duration> recentHandlingTimes(TaskRef task, int limit) {
    return jdbc.sql("""
            SELECT created_at, closed_at FROM observation
            WHERE task_ref = :task AND status = 'DECIDED'
            ORDER BY closed_at DESC LIMIT :limit""")
        .param("task", task.toString())
        .param("limit", limit)
        .query((row, index) -> Duration.between(
            row.getTimestamp("created_at").toInstant(), row.getTimestamp("closed_at").toInstant()))
        .list();
  }

  /** Open, decided and canceled counts of one task. */
  public record Volume(long open, long decided, long canceled) {

    public static final Volume NONE = new Volume(0, 0, 0);

    static Volume of(String status, long count) {
      return switch (status) {
        case "OPEN" -> new Volume(count, 0, 0);
        case "DECIDED" -> new Volume(0, count, 0);
        case "CANCELED" -> new Volume(0, 0, count);
        default -> throw new IllegalStateException("Unknown observation status " + status);
      };
    }

    Volume plus(Volume other) {
      return new Volume(open + other.open, decided + other.decided, canceled + other.canceled);
    }

    public long total() {
      return open + decided + canceled;
    }
  }
}
