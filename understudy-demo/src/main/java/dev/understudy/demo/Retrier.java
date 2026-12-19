package dev.understudy.demo;

import io.camunda.client.api.command.ClientHttpException;
import io.camunda.client.api.command.ClientStatusException;
import io.grpc.Status;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.Set;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Retries Camunda API calls that failed because the cluster was briefly unreachable or busy.
 *
 * <p>Only failures where the request was certainly <em>not</em> applied are retried (connection
 * refused, gRPC {@code UNAVAILABLE}/{@code RESOURCE_EXHAUSTED}, HTTP 429/502/503). Timeouts are
 * deliberately not retried: the command may have been applied, and repeating "start a claim"
 * would create a duplicate. Every other error is a real problem and is rethrown immediately.
 */
final class Retrier {

  private static final Logger LOG = LoggerFactory.getLogger(Retrier.class);

  private static final Set<Status.Code> TRANSIENT_GRPC_CODES =
      Set.of(Status.Code.UNAVAILABLE, Status.Code.RESOURCE_EXHAUSTED);
  private static final Set<Integer> TRANSIENT_HTTP_CODES = Set.of(429, 502, 503);
  private static final Duration INITIAL_BACKOFF = Duration.ofMillis(250);
  private static final Duration MAX_BACKOFF = Duration.ofSeconds(5);

  private final int maxAttempts;

  /** @param maxAttempts total attempts per call, including the first; at least 1 */
  Retrier(int maxAttempts) {
    if (maxAttempts < 1) {
      throw new IllegalArgumentException("maxAttempts must be at least 1: " + maxAttempts);
    }
    this.maxAttempts = maxAttempts;
  }

  /**
   * Runs {@code call}, retrying transient failures with exponential backoff.
   *
   * @param description what the call does, for log messages
   * @return the call's result
   * @throws RuntimeException the last failure, if it was not transient or attempts ran out
   */
  <T> T call(String description, Supplier<T> call) {
    Duration backoff = INITIAL_BACKOFF;
    for (int attempt = 1; ; attempt++) {
      try {
        return call.get();
      } catch (RuntimeException e) {
        if (attempt >= maxAttempts || !isTransient(e)) {
          throw e;
        }
        LOG.warn(
            "{} failed (attempt {}/{}), retrying in {} ms: {}",
            description, attempt, maxAttempts, backoff.toMillis(), e.getMessage());
        pause(backoff, e);
        Duration doubled = backoff.multipliedBy(2);
        backoff = doubled.compareTo(MAX_BACKOFF) < 0 ? doubled : MAX_BACKOFF;
      }
    }
  }

  static boolean isTransient(Throwable failure) {
    for (Throwable t = failure; t != null; t = t.getCause()) {
      if (t instanceof ClientStatusException status
          && TRANSIENT_GRPC_CODES.contains(status.getStatusCode())) {
        return true;
      }
      if (t instanceof ClientHttpException http && TRANSIENT_HTTP_CODES.contains(http.code())) {
        return true;
      }
      if (t instanceof ConnectException || t instanceof SocketTimeoutException) {
        return true;
      }
    }
    return false;
  }

  private static void pause(Duration backoff, RuntimeException failure) {
    try {
      Thread.sleep(backoff);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      failure.addSuppressed(interrupted);
      throw failure;
    }
  }
}
