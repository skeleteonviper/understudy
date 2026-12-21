package dev.understudy.support;

import java.util.UUID;
import java.util.function.Function;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.PlatformTransactionManager;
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
  public static final String POSTGRES_IMAGE = "postgres:17-alpine";

  private static final boolean POSTGRES = "postgres".equals(System.getProperty("understudy.test.database"));

  private final String url;
  private final String user;
  private final String password;
  private final SingleConnectionDataSource dataSource;
  private final JsonMapper json = JsonMapper.builder().build();

  private final Function<String, Flyway> flyway;

  public TestDatabase() {
    this("latest");
  }

  /** @param version the schema of an older Understudy version, which {@link #upgrade()} then brings up to date */
  public TestDatabase(String version) {
    String name = "test_" + UUID.randomUUID().toString().replace('-', '_');
    if (POSTGRES) {
      PostgreSQLContainer postgres = SharedPostgres.CONTAINER;
      url = postgres.getJdbcUrl() + "&currentSchema=" + name;
      user = postgres.getUsername();
      password = postgres.getPassword();
    } else {
      url = "jdbc:h2:mem:" + name + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH";
      user = "sa";
      password = "";
    }
    // The single connection also keeps the in-memory H2 database alive until close().
    dataSource = new SingleConnectionDataSource(url, user, password, true);
    flyway = target -> {
      FluentConfiguration configuration = Flyway.configure().dataSource(dataSource).target(target);
      return (POSTGRES ? configuration.schemas(name) : configuration).load();
    };
    flyway.apply(version).migrate();
  }

  public void upgrade() {
    flyway.apply("latest").migrate();
  }

  /** One shared connection: what most repository tests need. */
  public DataSource dataSource() {
    return dataSource;
  }

  public JdbcClient jdbc() {
    return JdbcClient.create(dataSource);
  }

  public PlatformTransactionManager transactions() {
    return new DataSourceTransactionManager(dataSource);
  }

  /**
   * A new connection to the same database on every call, as two Understudy replicas have: for tests
   * of what concurrent transactions do to each other.
   */
  public DataSource connections() {
    return new DriverManagerDataSource(url, user, password);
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
