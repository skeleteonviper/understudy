package dev.understudy.support;

import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import tools.jackson.databind.json.JsonMapper;

/**
 * A private in-memory H2 database in PostgreSQL mode, migrated with the production Flyway scripts,
 * so repository tests run the exact SQL Understudy runs. Each instance is a fresh database.
 */
public final class TestDatabase implements AutoCloseable {

  private final SingleConnectionDataSource dataSource;
  private final JsonMapper json = JsonMapper.builder().build();

  public TestDatabase() {
    dataSource = new SingleConnectionDataSource(
        "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
        "sa", "", true);
    Flyway.configure().dataSource(dataSource).load().migrate();
  }

  public JdbcClient jdbc() {
    return JdbcClient.create(dataSource);
  }

  public JsonMapper json() {
    return json;
  }

  @Override
  public void close() {
    dataSource.destroy();
  }
}
