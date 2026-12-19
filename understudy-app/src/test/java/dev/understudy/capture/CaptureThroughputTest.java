package dev.understudy.capture;

import static dev.understudy.support.Fixtures.OUTCOME;
import static dev.understudy.support.Fixtures.TASK;
import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import dev.understudy.capture.TaskEvent.Lifecycle;
import dev.understudy.challenger.ChallengerRepository;
import dev.understudy.challenger.ChallengerService;
import dev.understudy.challenger.PredictionRepository;
import dev.understudy.challenger.ShadowService;
import dev.understudy.config.UnderstudyProperties;
import dev.understudy.support.Fixtures;
import dev.understudy.support.TestDatabase;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

/**
 * Throughput of the capture path (what every global listener job costs Understudy) against a real
 * PostgreSQL: each user task is created, predicted in shadow by a trained challenger, completed and
 * scored, from several threads at once, each event in its own transaction as in the service.
 *
 * <p>Not part of the normal build. Run it with, for example:
 *
 * <pre>
 * mvn -pl understudy-app -am verify -Dtest=CaptureThroughputTest -Dsurefire.failIfNoSpecifiedTests=false \
 *     -Dunderstudy.load.events=10000 -Dunderstudy.load.threads=8
 * </pre>
 *
 * It needs Docker (Testcontainers starts and removes PostgreSQL) and prints events per second and
 * latency percentiles. See docs/11-performance.md for measured numbers.
 */
@EnabledIfSystemProperty(named = "understudy.load.events", matches = "\\d+")
class CaptureThroughputTest {

  private static final int EVENTS = Integer.getInteger("understudy.load.events", 0);
  private static final int THREADS = Integer.getInteger("understudy.load.threads", 8);
  /** Decisions recorded before the measured run, so a challenger exists and predicts every new task. */
  private static final int HISTORY = 200;
  /** Tasks run before measuring, so connection pool, JIT and PostgreSQL caches are warm. */
  private static final int WARM_UP_TASKS = 1_000;

  private static PostgreSQLContainer postgres;
  private static HikariDataSource dataSource;

  private final AtomicLong keys = new AtomicLong();
  private JdbcClient jdbc;
  private ChallengerService challengers;
  private CaptureService capture;
  private TransactionTemplate transaction;

  @BeforeAll
  static void startDatabase() {
    postgres = new PostgreSQLContainer(TestDatabase.POSTGRES_IMAGE);
    postgres.start();
    HikariConfig config = new HikariConfig();
    config.setJdbcUrl(postgres.getJdbcUrl());
    config.setUsername(postgres.getUsername());
    config.setPassword(postgres.getPassword());
    config.setMaximumPoolSize(THREADS);
    dataSource = new HikariDataSource(config);
    // Not through the pool: Flyway needs two connections, and the pool has one per thread.
    Flyway.configure()
        .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()).load().migrate();
  }

  @AfterAll
  static void stopDatabase() {
    dataSource.close();
    postgres.stop();
  }

  @Test
  void capturesAndScoresUserTaskEventsConcurrently() throws Exception {
    wireServices();
    runTasks(HISTORY, 1);
    transaction.executeWithoutResult(status -> challengers.train(TASK));
    runTasks(WARM_UP_TASKS, THREADS);

    int tasks = EVENTS / 2;
    long started = System.nanoTime();
    long[] latencies = runTasks(tasks, THREADS);
    Duration elapsed = Duration.ofNanos(System.nanoTime() - started);

    Arrays.sort(latencies);
    System.out.printf("%nCapture throughput on PostgreSQL: %d events (%d tasks) with %d threads in %.1f s: %.0f events/s; "
            + "latency per event p50 %.1f ms, p95 %.1f ms, p99 %.1f ms, max %.1f ms%n%n",
        latencies.length, tasks, THREADS, elapsed.toMillis() / 1000.0, latencies.length / (elapsed.toNanos() / 1e9),
        millis(percentile(latencies, 0.50)), millis(percentile(latencies, 0.95)), millis(percentile(latencies, 0.99)),
        millis(latencies[latencies.length - 1]));

    int all = HISTORY + WARM_UP_TASKS + tasks;
    assertThat(count("SELECT COUNT(*) FROM observation WHERE status = 'DECIDED'")).isEqualTo(all);
    assertThat(count("SELECT COUNT(*) FROM prediction WHERE scored_at IS NOT NULL")).isEqualTo(WARM_UP_TASKS + tasks);
  }

  private void wireServices() {
    JsonMapper json = JsonMapper.builder().build();
    UnderstudyProperties properties = Fixtures.properties();
    jdbc = JdbcClient.create(dataSource);
    ObservationRepository observations = new ObservationRepository(jdbc, json);
    PredictionRepository predictions = new PredictionRepository(jdbc, json);
    challengers = new ChallengerService(
        new ChallengerRepository(jdbc, json), predictions, observations, properties, Fixtures.metrics());
    capture = new CaptureService(
        observations,
        new PendingTextRepository(jdbc, json),
        new ShadowService(challengers, predictions, properties, Fixtures.metrics()),
        properties);
    transaction = new TransactionTemplate(new JdbcTransactionManager(dataSource));
  }

  /** Creates and completes {@code tasks} user tasks; returns the latency of every event in nanoseconds. */
  private long[] runTasks(int tasks, int threads) throws Exception {
    long[] latencies = new long[tasks * 2];
    try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
      List<Future<?>> workers = new ArrayList<>();
      for (int worker = 0; worker < threads; worker++) {
        int first = worker;
        workers.add(pool.submit(() -> {
          for (int task = first; task < tasks; task += threads) {
            long key = keys.incrementAndGet();
            Map<String, Object> inputs = claim();
            latencies[task * 2] = timed(event(Lifecycle.CREATING, key, inputs));
            latencies[task * 2 + 1] = timed(event(Lifecycle.COMPLETING, key, decided(inputs)));
          }
        }));
      }
      for (Future<?> future : workers) {
        future.get();
      }
    }
    return latencies;
  }

  private long timed(TaskEvent event) {
    long start = System.nanoTime();
    transaction.executeWithoutResult(status -> capture.record(event));
    return System.nanoTime() - start;
  }

  private static Map<String, Object> claim() {
    ThreadLocalRandom random = ThreadLocalRandom.current();
    return Map.of("claimAmount", random.nextInt(50, 5_000), "claimType", random.nextBoolean() ? "GLASS" : "MOTOR");
  }

  /** The people's rule the challenger learns: small claims are approved, the rest reviewed. */
  private static Map<String, Object> decided(Map<String, Object> inputs) {
    String decision = (int) inputs.get("claimAmount") < 1_000 ? "APPROVE" : "REVIEW";
    return Map.of("claimAmount", inputs.get("claimAmount"), "claimType", inputs.get("claimType"), OUTCOME, decision);
  }

  private static TaskEvent event(Lifecycle lifecycle, long key, Map<String, Object> variables) {
    return new TaskEvent(lifecycle, TASK, key, key, "load-test", variables, Instant.now());
  }

  private long count(String sql) {
    return jdbc.sql(sql).query(Long.class).single();
  }

  private static long percentile(long[] sorted, double fraction) {
    return sorted[(int) Math.ceil(fraction * sorted.length) - 1];
  }

  private static double millis(long nanos) {
    return nanos / 1e6;
  }
}
