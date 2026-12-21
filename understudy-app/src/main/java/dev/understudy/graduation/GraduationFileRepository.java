package dev.understudy.graduation;

import dev.understudy.domain.TaskRef;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Stores the files of graduation proposals, one set per task and challenger version. They live in
 * the database rather than on a node's disk, so every replica serves and deploys the same files.
 */
@Repository
public class GraduationFileRepository {

  private final JdbcClient jdbc;

  public GraduationFileRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Stores a proposal's files. They replace an earlier proposal of the same challenger version, which
   * only happens when that one is not deployed (any more). Call it in the transaction that marks the
   * challenger graduated, so a graduated challenger always has its files and a failed graduation
   * changes none.
   *
   * @param files file name to content
   */
  public void save(TaskRef task, int challengerVersion, Map<String, String> files) {
    jdbc.sql("DELETE FROM graduation_file WHERE task_ref = :task AND challenger_version = :version")
        .param("task", task.toString()).param("version", challengerVersion).update();
    Timestamp now = Timestamp.from(Instant.now());
    files.forEach((name, content) -> jdbc.sql("""
            INSERT INTO graduation_file (task_ref, challenger_version, file_name, content, created_at)
            VALUES (:task, :version, :name, :content, :at)""")
        .param("task", task.toString())
        .param("version", challengerVersion)
        .param("name", name)
        .param("content", content)
        .param("at", now)
        .update());
  }

  /** The proposal's files by name; empty when no proposal was stored for this version. */
  public Map<String, String> load(TaskRef task, int challengerVersion) {
    Map<String, String> files = new LinkedHashMap<>();
    jdbc.sql("""
            SELECT file_name, content FROM graduation_file
            WHERE task_ref = :task AND challenger_version = :version ORDER BY file_name""")
        .param("task", task.toString())
        .param("version", challengerVersion)
        .query(row -> {
          files.put(row.getString("file_name"), row.getString("content"));
        });
    return files;
  }

  /** One file of a proposal; empty when no proposal with that file was stored for this version. */
  public Optional<String> file(TaskRef task, int challengerVersion, String fileName) {
    return jdbc.sql("""
            SELECT content FROM graduation_file
            WHERE task_ref = :task AND challenger_version = :version AND file_name = :name""")
        .param("task", task.toString())
        .param("version", challengerVersion)
        .param("name", fileName)
        .query(String.class)
        .optional();
  }

  /** The contents a file had in every proposal of the task, oldest first. */
  public List<String> everStored(TaskRef task, String fileName) {
    return jdbc.sql("""
            SELECT content FROM graduation_file WHERE task_ref = :task AND file_name = :name
            ORDER BY challenger_version""")
        .param("task", task.toString())
        .param("name", fileName)
        .query(String.class)
        .list();
  }

  public boolean exists(TaskRef task, int challengerVersion) {
    return jdbc.sql("""
            SELECT COUNT(*) FROM graduation_file WHERE task_ref = :task AND challenger_version = :version""")
        .param("task", task.toString())
        .param("version", challengerVersion)
        .query(Long.class)
        .single() > 0;
  }
}
