package dev.understudy.capture;

import dev.understudy.domain.TaskRef;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** The queue of texts to read. A claim is a lease, so a replica that dies never strands a text. */
@Repository
public class PendingTextRepository {

  private static final TypeReference<Map<String, Object>> TEXTS = new TypeReference<>() {};

  private final JdbcClient jdbc;
  private final JsonMapper json;

  public PendingTextRepository(JdbcClient jdbc, JsonMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  /** @param attempts how often reading was tried, this claim included */
  public record PendingText(long userTaskKey, TaskRef task, Map<String, Object> texts, int attempts) {}

  public void add(long userTaskKey, TaskRef task, Map<String, Object> texts) {
    jdbc.sql("""
            INSERT INTO pending_text (user_task_key, task_ref, texts, attempts, claimed_until)
            VALUES (:key, :task, :texts, 0, :never) ON CONFLICT DO NOTHING""")
        .param("key", userTaskKey)
        .param("task", task.toString())
        .param("texts", json.writeValueAsString(texts))
        .param("never", Timestamp.from(Instant.EPOCH)) // due at once, whatever the clocks of the replicas say
        .update();
  }

  /** Claims up to {@code limit} texts that no replica is working on. */
  public List<PendingText> claim(int limit, Duration lease) {
    Instant now = Instant.now();
    return jdbc.sql("""
            SELECT user_task_key, task_ref, texts, attempts FROM pending_text
            WHERE claimed_until <= :now ORDER BY user_task_key LIMIT :limit""")
        .param("now", Timestamp.from(now))
        .param("limit", limit)
        .query((row, index) -> new PendingText(
            row.getLong("user_task_key"),
            TaskRef.parse(row.getString("task_ref")),
            json.readValue(row.getString("texts"), TEXTS),
            row.getInt("attempts") + 1))
        .list().stream()
        .filter(text -> jdbc.sql("""
                UPDATE pending_text SET claimed_until = :until, attempts = :attempts
                WHERE user_task_key = :key AND attempts = :attempts - 1""")
            .param("until", Timestamp.from(now.plus(lease)))
            .param("attempts", text.attempts())
            .param("key", text.userTaskKey())
            .update() == 1)
        .toList();
  }

  /** False when another replica finished it first. */
  public boolean remove(long userTaskKey) {
    return jdbc.sql("DELETE FROM pending_text WHERE user_task_key = :key").param("key", userTaskKey).update() == 1;
  }
}
