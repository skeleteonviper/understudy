package dev.understudy.challenger;

import dev.understudy.challenger.Challenger.Pause;
import dev.understudy.config.CurrentUser.Actor;
import dev.understudy.config.CurrentUser;
import dev.understudy.domain.ConflictException;
import dev.understudy.domain.TaskRef;
import dev.understudy.learning.Backtest;
import dev.understudy.learning.DecisionTree;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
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
      "id, task_ref, version, status, status_reason, model, backtest, reader, created_at, status_changed_at,"
          + " learn_from, paused_version, paused_reason, policy_fingerprint";

  /** Width of the reason columns. */
  private static final int MAX_REASON_LENGTH = 1000;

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
   * @param learnFrom the date its training data starts at, or null for every decision
   * @param policy the fingerprint of the policy it was trained with
   * @param reason why it was trained, stored as its status reason
   * @return the challenger, or empty when a concurrent training already claimed this version
   */
  public Optional<Challenger> insert(
      TaskRef task, int version, DecisionTree tree, Backtest backtest, String reader, Instant learnFrom, String policy,
      String reason) {
    Instant now = now();
    KeyHolder key = new GeneratedKeyHolder();
    int inserted = jdbc.sql("""
            INSERT INTO challenger
              (task_ref, version, status, status_reason, model, backtest, reader, created_at, status_changed_at, learn_from,
               policy_fingerprint)
            VALUES (:task, :version, :status, :reason, :model, :backtest, :reader, :at, :at, :learnFrom, :policy)
            ON CONFLICT DO NOTHING""")
        .param("task", task.toString())
        .param("version", version)
        .param("status", ChallengerStatus.SHADOW.name())
        .param("reason", reason)
        .param("model", json.writeValueAsString(tree))
        .param("backtest", json.writeValueAsString(backtest))
        .param("reader", reader)
        .param("learnFrom", learnFrom == null ? null : Timestamp.from(learnFrom), Types.TIMESTAMP)
        .param("policy", policy)
        .param("at", Timestamp.from(now))
        .update(key, "id");
    if (inserted == 0) {
      return Optional.empty();
    }
    long id = key.getKeyAs(Number.class).longValue();
    models.put(id, new Model(tree, backtest));
    recordStatusChange(id, null, ChallengerStatus.SHADOW, reason, now);
    return Optional.of(new Challenger(
        id, task, version, ChallengerStatus.SHADOW, reason, tree, backtest, reader, now, now,
        learnFrom, null, policy));
  }

  /**
   * Moves a challenger to a new status, but only from the status the caller saw, so two concurrent
   * transitions (say, a manual graduation and an automatic demotion, on any two nodes) cannot
   * silently overwrite each other: the second waits for the first's row lock and then matches no
   * row. A pause ends with the status it paused. The change is appended to the status history; call it
   * in the caller's transaction, so the status and its history always agree.
   *
   * @throws ConflictException when the challenger changed status in the meantime
   */
  public Challenger updateStatus(Challenger challenger, ChallengerStatus status, String reason) {
    Instant now = now();
    int updated = jdbc.sql("""
            UPDATE challenger SET status = :status, status_reason = :reason, status_changed_at = :at,
              paused_version = NULL, paused_reason = NULL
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
        challenger.tree(), challenger.backtest(), challenger.reader(), challenger.createdAt(), now,
        challenger.learnFrom(), null, challenger.policy());
  }

  /**
   * Pauses a graduated challenger, or replaces the reason it is paused for.
   *
   * @return false when it is not graduated any more or already paused for this reason, e.g. by another node
   */
  public boolean pause(Challenger challenger, Pause pause) {
    String reason = truncate(pause.reason());
    int updated = jdbc.sql("""
            UPDATE challenger SET paused_version = :version, paused_reason = :reason
            WHERE id = :id AND status = 'GRADUATED' AND COALESCE(paused_reason, '') <> :reason""")
        .param("version", pause.processVersion())
        .param("reason", reason)
        .param("id", challenger.id())
        .update();
    return updated == 1 && recordPauseChange(challenger, "paused: " + reason);
  }

  /**
   * Ends the pause the caller saw, and only that one: when the process changed once more in the meantime, the
   * challenger is paused for another reason now, which nobody has looked at.
   *
   * @return false when it was not paused (any more), or is paused for another reason
   */
  public boolean resume(Challenger challenger, String reason) {
    if (challenger.pause() == null) {
      return false;
    }
    int updated = jdbc.sql("""
            UPDATE challenger SET paused_version = NULL, paused_reason = NULL
            WHERE id = :id AND status = 'GRADUATED' AND paused_reason = :seen""")
        .param("seen", challenger.pause().reason())
        .param("id", challenger.id())
        .update();
    return updated == 1 && recordPauseChange(challenger, "resumed: " + reason);
  }

  /** The history keeps a pause and its end as changes from GRADUATED to GRADUATED. */
  private boolean recordPauseChange(Challenger challenger, String history) {
    recordStatusChange(challenger.id(), ChallengerStatus.GRADUATED, ChallengerStatus.GRADUATED, truncate(history), now());
    return true;
  }

  /** Longer reasons are cut: a long list of changes must never keep a challenger from being paused. */
  private static String truncate(String reason) {
    return reason.length() <= MAX_REASON_LENGTH ? reason : reason.substring(0, MAX_REASON_LENGTH - 3) + "...";
  }

  /** The process model its graduation was approved for: element id to content hash. */
  public Optional<Map<String, String>> approvedProcess(Challenger challenger) {
    return approvedModel(challenger, "approved_process");
  }

  public void approveProcess(Challenger challenger, Map<String, String> process) {
    approveModel(challenger, "approved_process", process);
  }

  /** The generated child process an operator confirmed; empty while only the stored proposal's is approved. */
  public Optional<Map<String, String>> approvedChild(Challenger challenger) {
    return approvedModel(challenger, "approved_child");
  }

  /** @param child null when only the one of the stored proposal is approved */
  public void approveChild(Challenger challenger, Map<String, String> child) {
    approveModel(challenger, "approved_child", child);
  }

  /** @param column a constant of this class, never a value from outside */
  private Optional<Map<String, String>> approvedModel(Challenger challenger, String column) {
    return jdbc.sql("SELECT %1$s FROM challenger WHERE id = :id AND %1$s IS NOT NULL".formatted(column))
        .param("id", challenger.id())
        .query(String.class)
        .optional()
        .map(stored -> json.readValue(stored, new TypeReference<Map<String, String>>() {}));
  }

  private void approveModel(Challenger challenger, String column, Map<String, String> model) {
    jdbc.sql("UPDATE challenger SET %s = :model WHERE id = :id".formatted(column))
        .param("model", model == null ? null : json.writeValueAsString(model), Types.VARCHAR)
        .param("id", challenger.id())
        .update();
  }

  public void processChecked(Challenger challenger) {
    jdbc.sql("UPDATE challenger SET process_checked_at = :at WHERE id = :id")
        .param("at", Timestamp.from(now()))
        .param("id", challenger.id())
        .update();
  }

  /** When any replica last compared its processes with the approved ones; empty before the first time. */
  public Optional<Instant> processCheckedAt(Challenger challenger) {
    return jdbc.sql("SELECT process_checked_at FROM challenger WHERE id = :id AND process_checked_at IS NOT NULL")
        .param("id", challenger.id())
        .query((row, index) -> row.getTimestamp("process_checked_at").toInstant())
        .optional();
  }

  private void recordStatusChange(long challengerId, ChallengerStatus from, ChallengerStatus to, String reason, Instant at) {
    Actor by = CurrentUser.actor();
    jdbc.sql("""
            INSERT INTO challenger_status_change
              (challenger_id, from_status, status, reason, changed_at, changed_by, changed_by_id)
            VALUES (:challenger, :from, :to, :reason, :at, :by, :byId)""")
        .param("challenger", challengerId)
        .param("from", from == null ? null : from.name())
        .param("to", to.name())
        .param("reason", reason)
        .param("at", Timestamp.from(at))
        .param("by", by.name())
        .param("byId", by.id())
        .update();
  }

  /** Who brought the challenger into its present status; pauses and deployments do not count. */
  public Optional<Actor> statusChangedBy(Challenger challenger) {
    return jdbc.sql("SELECT changed_by, changed_by_id FROM challenger_status_change WHERE challenger_id = :id"
            + " AND from_status IS DISTINCT FROM status ORDER BY id DESC LIMIT 1")
        .param("id", challenger.id())
        .query((row, index) -> new Actor(row.getString("changed_by"), row.getString("changed_by_id")))
        .optional();
  }

  /** Adds an event that leaves the status as it is, e.g. a deployment, to the status history. */
  public void recordEvent(Challenger challenger, String event) {
    recordStatusChange(challenger.id(), challenger.status(), challenger.status(), truncate(event), now());
  }

  /** Microseconds: the precision PostgreSQL and H2 store, so a returned challenger equals its reloaded self. */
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
        row.getTimestamp("status_changed_at").toInstant(),
        row.getTimestamp("learn_from") == null ? null : row.getTimestamp("learn_from").toInstant(),
        row.getString("paused_reason") == null
            ? null : new Pause(row.getInt("paused_version"), row.getString("paused_reason")),
        row.getString("policy_fingerprint"));
  }

  /** The immutable, cacheable part of a challenger row. */
  private record Model(DecisionTree tree, Backtest backtest) {}
}
