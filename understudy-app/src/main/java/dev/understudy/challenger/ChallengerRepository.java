package dev.understudy.challenger;

import dev.understudy.config.CurrentUser;
import dev.understudy.domain.ConflictException;
import dev.understudy.domain.TaskRef;
import dev.understudy.learning.Backtest;
import dev.understudy.learning.DecisionTree;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stores challenger versions and the history of their status. The learned tree and its backtest
 * never change after training, so they are deserialised once per challenger and cached: the route
 * worker reads the current challenger on every graduated process instance and must not re-parse a
 * model each time. The cache holds only immutable data, so replicas never disagree because of it.
 */
@Repository
public class ChallengerRepository {

  private static final String COLUMNS =
      "id, task_ref, version, status, status_reason, model, backtest, reader, created_at, status_changed_at";

  private final JdbcClient jdbc;
  private final JsonMapper json;
  private final Map<Long, Model> models = new ConcurrentHashMap<>();

  public ChallengerRepository(JdbcClient jdbc, JsonMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  /** The task's latest challenger that has not been replaced, if it was ever trained. */
  public Optional<Challenger> current(TaskRef task) {
    return jdbc.sql("SELECT " + COLUMNS + " FROM challenger WHERE task_ref = :task AND status <> 'RETIRED'"
            + " ORDER BY version DESC LIMIT 1")
        .param("task", task.toString())
        .query(this::map)
        .optional();
  }

  /** One version of the task's challengers, retired or not. */
  public Optional<Challenger> version(TaskRef task, int version) {
    return jdbc.sql("SELECT " + COLUMNS + " FROM challenger WHERE task_ref = :task AND version = :version")
        .param("task", task.toString())
        .param("version", version)
        .query(this::map)
        .optional();
  }

  /** The version number the task's next challenger gets; versions are never reused. */
  public int nextVersion(TaskRef task) {
    return jdbc.sql("SELECT COALESCE(MAX(version), 0) + 1 FROM challenger WHERE task_ref = :task")
        .param("task", task.toString())
        .query(Integer.class)
        .single();
  }

  /**
   * Saves a newly trained challenger in {@link ChallengerStatus#SHADOW} and records that as its first
   * status change. Call it in the caller's transaction.
   *
   * <p>The unique task and version decide between concurrent trainings, on this node or another: the
   * insert that comes second does nothing, and its caller gets an empty result rather than an error
   * that would abort the whole transaction on PostgreSQL.
   *
   * @param reason why it was trained, stored as its status reason
   * @return the challenger, or empty when a concurrent training already claimed this version
   */
  public Optional<Challenger> insert(
      TaskRef task, int version, DecisionTree tree, Backtest backtest, String reader, String reason) {
    Instant now = now();
    KeyHolder key = new GeneratedKeyHolder();
    int inserted = jdbc.sql("""
            INSERT INTO challenger
              (task_ref, version, status, status_reason, model, backtest, reader, created_at, status_changed_at)
            VALUES (:task, :version, :status, :reason, :model, :backtest, :reader, :at, :at)
            ON CONFLICT DO NOTHING""")
        .param("task", task.toString())
        .param("version", version)
        .param("status", ChallengerStatus.SHADOW.name())
        .param("reason", reason)
        .param("model", json.writeValueAsString(tree))
        .param("backtest", json.writeValueAsString(backtest))
        .param("reader", reader)
        .param("at", Timestamp.from(now))
        .update(key, "id");
    if (inserted == 0) {
      return Optional.empty();
    }
    long id = key.getKeyAs(Number.class).longValue();
    models.put(id, new Model(tree, backtest));
    recordStatusChange(id, null, ChallengerStatus.SHADOW, reason, now);
    return Optional.of(new Challenger(
        id, task, version, ChallengerStatus.SHADOW, reason, tree, backtest, reader, now, now));
  }

  /**
   * Moves a challenger to a new status, but only from the status the caller saw, so two concurrent
   * transitions (say, a manual graduation and an automatic demotion, on any two nodes) cannot
   * silently overwrite each other: the second waits for the first's row lock and then matches no
   * row. The change is appended to the status history; call it in the caller's transaction, so the
   * status and its history always agree.
   *
   * @throws ConflictException when the challenger changed status in the meantime
   */
  public Challenger updateStatus(Challenger challenger, ChallengerStatus status, String reason) {
    Instant now = now();
    int updated = jdbc.sql("""
            UPDATE challenger SET status = :status, status_reason = :reason, status_changed_at = :at
            WHERE id = :id AND status = :expected""")
        .param("status", status.name())
        .param("reason", reason)
        .param("at", Timestamp.from(now))
        .param("id", challenger.id())
        .param("expected", challenger.status().name())
        .update();
    if (updated == 0) {
      throw new ConflictException("Challenger v%d of %s is no longer %s; reload and try again"
          .formatted(challenger.version(), challenger.task(), challenger.status()));
    }
    recordStatusChange(challenger.id(), challenger.status(), status, reason, now);
    return new Challenger(challenger.id(), challenger.task(), challenger.version(), status, reason,
        challenger.tree(), challenger.backtest(), challenger.reader(), challenger.createdAt(), now);
  }

  private void recordStatusChange(long challengerId, ChallengerStatus from, ChallengerStatus to, String reason, Instant at) {
    jdbc.sql("""
            INSERT INTO challenger_status_change (challenger_id, from_status, status, reason, changed_at, changed_by)
            VALUES (:challenger, :from, :to, :reason, :at, :by)""")
        .param("challenger", challengerId)
        .param("from", from == null ? null : from.name())
        .param("to", to.name())
        .param("reason", reason)
        .param("at", Timestamp.from(at))
        .param("by", CurrentUser.name())
        .update();
  }

  /** Microseconds: the precision PostgreSQL and H2 store, so a returned challenger equals its reloaded self. */
  /** Who brought the challenger into its present status. */
  public Optional<String> statusChangedBy(Challenger challenger) {
    return jdbc.sql("SELECT changed_by FROM challenger_status_change WHERE challenger_id = :id ORDER BY id DESC LIMIT 1")
        .param("id", challenger.id())
        .query((row, index) -> Optional.ofNullable(row.getString("changed_by")))
        .single();
  }

  private static Instant now() {
    return Instant.now().truncatedTo(ChronoUnit.MICROS);
  }

  private Challenger map(ResultSet row, int index) throws SQLException {
    long id = row.getLong("id");
    String model = row.getString("model");
    String backtest = row.getString("backtest");
    Model parsed = models.computeIfAbsent(id, ignored ->
        new Model(json.readValue(model, DecisionTree.class), json.readValue(backtest, Backtest.class)));
    return new Challenger(
        id,
        TaskRef.parse(row.getString("task_ref")),
        row.getInt("version"),
        ChallengerStatus.valueOf(row.getString("status")),
        row.getString("status_reason"),
        parsed.tree(),
        parsed.backtest(),
        row.getString("reader"),
        row.getTimestamp("created_at").toInstant(),
        row.getTimestamp("status_changed_at").toInstant());
  }

  /** The immutable, cacheable part of a challenger row. */
  private record Model(DecisionTree tree, Backtest backtest) {}
}
