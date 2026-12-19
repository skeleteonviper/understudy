package dev.understudy.challenger;

import dev.understudy.learning.DecisionTree.Verdict;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stores what challengers predicted in shadow mode and scores those predictions once the person
 * decides. Writes are idempotent, because listener jobs can be redelivered.
 */
@Repository
public class PredictionRepository {

  private static final TypeReference<Map<String, Object>> INPUTS = new TypeReference<>() {};

  /**
   * Aggregates scored predictions into {@link AgreementStats}. {@code %s} is the row source, so
   * lifetime and drift-window statistics are counted by exactly the same rules.
   */
  private static final String AGGREGATE = """
      SELECT COUNT(*) AS scored,
             COALESCE(SUM(CASE WHEN predicted IS NULL THEN 1 ELSE 0 END), 0) AS abstained,
             COALESCE(SUM(CASE WHEN agreed = TRUE THEN 1 ELSE 0 END), 0) AS agreed,
             COALESCE(SUM(CASE WHEN predicted IS NOT NULL AND confidence >= :min THEN 1 ELSE 0 END), 0) AS confident,
             COALESCE(SUM(CASE WHEN predicted IS NOT NULL AND confidence >= :min AND agreed = TRUE THEN 1 ELSE 0 END), 0)
               AS confident_agreed
      FROM %s""";

  private final JdbcClient jdbc;
  private final JsonMapper json;

  public PredictionRepository(JdbcClient jdbc, JsonMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  /**
   * Records a challenger's prediction for a newly created task; an empty verdict is stored as an
   * abstention. Returns false when this prediction was already recorded.
   */
  public boolean save(long userTaskKey, long challengerId, Optional<Verdict> verdict) {
    try {
      jdbc.sql("""
              INSERT INTO prediction (user_task_key, challenger_id, predicted, confidence, rule_id, created_at)
              VALUES (:key, :challenger, :predicted, :confidence, :rule, :at)""")
          .param("key", userTaskKey)
          .param("challenger", challengerId)
          .param("predicted", verdict.map(Verdict::label).orElse(null))
          .param("confidence", verdict.map(Verdict::confidence).orElse(0.0))
          .param("rule", verdict.map(Verdict::ruleId).orElse(null))
          .param("at", Timestamp.from(Instant.now()))
          .update();
      return true;
    } catch (DuplicateKeyException redelivered) {
      return false;
    }
  }

  /**
   * Compares every not yet scored prediction for a task with the person's decision. Abstentions
   * are scored too (agreed stays null), so they count towards coverage. Returns only the
   * predictions this call scored, so a redelivered or concurrent completion reports each one once.
   */
  public List<ScoredPrediction> score(long userTaskKey, String outcome) {
    record Unscored(long challengerId, String predicted, double confidence) {}
    List<Unscored> unscored = jdbc.sql("""
            SELECT challenger_id, predicted, confidence FROM prediction
            WHERE user_task_key = :key AND scored_at IS NULL""")
        .param("key", userTaskKey)
        .query((row, index) ->
            new Unscored(row.getLong("challenger_id"), row.getString("predicted"), row.getDouble("confidence")))
        .list();
    Timestamp at = Timestamp.from(Instant.now());
    // Row by row, each guarded by scored_at, so a row another transaction scored first is not reported again
    return unscored.stream()
        .filter(prediction -> jdbc.sql("""
                UPDATE prediction
                SET agreed = CASE WHEN predicted IS NULL THEN NULL WHEN predicted = :outcome THEN TRUE ELSE FALSE END,
                    scored_at = :at
                WHERE user_task_key = :key AND challenger_id = :challenger AND scored_at IS NULL""")
            .param("outcome", outcome)
            .param("at", at)
            .param("key", userTaskKey)
            .param("challenger", prediction.challengerId())
            .update() == 1)
        .map(prediction -> new ScoredPrediction(prediction.predicted(), prediction.confidence(), outcome))
        .toList();
  }

  /** Agreement over every scored prediction of a challenger. */
  public AgreementStats stats(long challengerId, double minConfidence) {
    return aggregate("prediction WHERE challenger_id = :challenger AND scored_at IS NOT NULL", challengerId, minConfidence, Map.of());
  }

  /**
   * Agreement over a challenger's most recently scored confident predictions: after graduation
   * these are the audit samples, the only cases where people still check the challenger.
   */
  public AgreementStats recentConfidentStats(long challengerId, double minConfidence, int window) {
    String recent = """
        (SELECT predicted, confidence, agreed FROM prediction
         WHERE challenger_id = :challenger AND scored_at IS NOT NULL AND predicted IS NOT NULL AND confidence >= :min
         ORDER BY scored_at DESC, user_task_key DESC LIMIT :window) recent""";
    return aggregate(recent, challengerId, minConfidence, Map.of("window", window));
  }

  /** Decided tasks where the challenger predicted something else than the person, newest first. */
  public List<Disagreement> disagreements(long challengerId, int limit) {
    return jdbc.sql("""
            SELECT p.user_task_key, o.inputs, o.outcome, o.decided_by, p.predicted, p.confidence, p.rule_id, o.closed_at
            FROM prediction p JOIN observation o ON o.user_task_key = p.user_task_key
            WHERE p.challenger_id = :challenger AND p.agreed = FALSE
            ORDER BY o.closed_at DESC, p.user_task_key DESC LIMIT :limit""")
        .param("challenger", challengerId)
        .param("limit", limit)
        .query((row, index) -> new Disagreement(
            row.getLong("user_task_key"),
            row.getString("inputs") == null ? Map.of() : json.readValue(row.getString("inputs"), INPUTS),
            row.getString("outcome"),
            row.getString("decided_by"),
            row.getString("predicted"),
            row.getDouble("confidence"),
            row.getString("rule_id"),
            row.getTimestamp("closed_at").toInstant()))
        .list();
  }

  private AgreementStats aggregate(String source, long challengerId, double minConfidence, Map<String, ?> params) {
    return jdbc.sql(AGGREGATE.formatted(source))
        .param("challenger", challengerId)
        .param("min", minConfidence)
        .params(params)
        .query((row, index) -> new AgreementStats(
            row.getLong("scored"),
            row.getLong("abstained"),
            row.getLong("agreed"),
            row.getLong("confident"),
            row.getLong("confident_agreed")))
        .single();
  }
}
