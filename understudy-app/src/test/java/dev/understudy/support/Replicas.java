package dev.understudy.support;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs the same work on two simulated replicas at the same time: two threads, each with its own
 * database connection and transaction, as two Understudy nodes behind a load balancer have.
 */
public final class Replicas {

  private static final Duration TIMEOUT = Duration.ofSeconds(30);

  private final DataSource connections;
  private final TransactionTemplate transactions;

  /** A meeting point both replicas reach before either goes on, to force the worst interleaving. */
  private final CyclicBarrier meetingPoint = new CyclicBarrier(2);

  public Replicas(TestDatabase database) {
    this.connections = database.connections();
    this.transactions = new TransactionTemplate(new DataSourceTransactionManager(connections));
  }

  /** Database access for the replicas' repositories: it takes part in each replica's transaction. */
  public JdbcClient jdbc() {
    return JdbcClient.create(connections);
  }

  /** The replicas' transactions, for services that manage their own. */
  public TransactionTemplate transactions() {
    return transactions;
  }

  /** What one replica's work returned, or the exception it ended with. */
  public record Outcome<T>(T value, RuntimeException failure) {

    public boolean succeeded() {
      return failure == null;
    }
  }

  /** Runs the work on both replicas at once, each in a transaction of its own, and waits for both. */
  public <T> List<Outcome<T>> run(Supplier<T> work) {
    ExecutorService replicas = Executors.newFixedThreadPool(2);
    try {
      List<Future<Outcome<T>>> outcomes = List.of(
          replicas.submit(() -> attempt(work)), replicas.submit(() -> attempt(work)));
      return List.of(outcomes.get(0).get(TIMEOUT.toSeconds(), TimeUnit.SECONDS),
          outcomes.get(1).get(TIMEOUT.toSeconds(), TimeUnit.SECONDS));
    } catch (InterruptedException | ExecutionException | TimeoutException e) {
      throw new IllegalStateException("The replicas did not finish", e);
    } finally {
      replicas.shutdownNow();
    }
  }

  /**
   * Call from inside the work: returns once both replicas got here, so both have read the state
   * before either of them writes.
   */
  public void meet() {
    try {
      meetingPoint.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
    } catch (InterruptedException | BrokenBarrierException | TimeoutException e) {
      throw new IllegalStateException("The other replica never reached the meeting point", e);
    }
  }

  private <T> Outcome<T> attempt(Supplier<T> work) {
    try {
      return new Outcome<>(transactions.execute(status -> work.get()), null);
    } catch (RuntimeException e) {
      return new Outcome<>(null, e);
    }
  }
}
