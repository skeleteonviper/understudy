package dev.understudy.support;

import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

/**
 * A fresh, private database migrated with the production Flyway scripts, so repository tests run
 * the exact SQL Understudy runs.
 *
 * <p>By default it is an in-memory H2 database in PostgreSQL mode, which needs nothing installed.
 * With {@code -Dunderstudy.test.database=postgres} it is a schema of its own in a real PostgreSQL
 * (one Testcontainers container shared by the whole test run, so Docker is needed). The CI runs
 * both, so SQL that only H2 accepts cannot slip through.
 */
public final class TestDatabase implements AutoCloseable {

  /** The PostgreSQL major version Understudy is tested against. */
  private static final String POSTGRES_IMAGE = "postgres:17-alpine";

  private static final boolean POSTGRES = "postgres".equals(System.getProperty("understudy.test.database"));

  private final SingleConnectionDataSource dataSource;
  private final JsonMapper json = JsonMapper.builder().build();

  public TestDatabase() {
    String name = "test_" + UUID.randomUUID().toString().replace('-', '_');
    if (POSTGRES) {
      PostgreSQLContainer postgres = SharedPostgres.CONTAINER;
      dataSource = new SingleConnectionDataSource(
          postgres.getJdbcUrl() + "&currentSchema=" + name, postgres.getUsername(), postgres.getPassword(), true);
      Flyway.configure().dataSource(dataSource).schemas(name).load().migrate();
    } else {
      dataSource = new SingleConnectionDataSource(
          "jdbc:h2:mem:" + name + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
          "sa", "", true);
      Flyway.configure().dataSource(dataSource).load().migrate();
    }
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

  /** Started on first use only, so H2 runs never need Docker; Testcontainers removes it after the run. */
  private static final class SharedPostgres {

    static final PostgreSQLContainer CONTAINER = start();

    private static PostgreSQLContainer start() {
      PostgreSQLContainer container = new PostgreSQLContainer(POSTGRES_IMAGE);
      container.start();
      return container;
    }
  }
}
