package dev.understudy.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.camunda.client.api.command.ClientException;
import io.camunda.client.api.command.ClientHttpException;
import io.camunda.client.api.command.ClientStatusException;
import io.grpc.Status;
import java.net.ConnectException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

class RetrierTest {

  @Test
  void retriesTransientFailuresUntilTheCallSucceeds() {
    AtomicInteger calls = new AtomicInteger();

    String result =
        new Retrier(3)
            .call(
                "test call",
                () -> {
                  if (calls.incrementAndGet() == 1) {
                    throw new ClientHttpException(503, "Service Unavailable");
                  }
                  return "done";
                });

    assertThat(result).isEqualTo("done");
    assertThat(calls).hasValue(2);
  }

  @Test
  void givesUpAfterTheConfiguredAttempts() {
    AtomicInteger calls = new AtomicInteger();
    Supplier<String> alwaysUnavailable =
        () -> {
          calls.incrementAndGet();
          throw new ClientStatusException(Status.UNAVAILABLE, null);
        };

    assertThatThrownBy(() -> new Retrier(2).call("test call", alwaysUnavailable))
        .isInstanceOf(ClientStatusException.class);
    assertThat(calls).hasValue(2);
  }

  @Test
  void doesNotRetryPermanentFailures() {
    AtomicInteger calls = new AtomicInteger();
    Supplier<String> notFound =
        () -> {
          calls.incrementAndGet();
          throw new ClientHttpException(404, "Not Found");
        };

    assertThatThrownBy(() -> new Retrier(5).call("test call", notFound))
        .isInstanceOf(ClientHttpException.class);
    assertThat(calls).hasValue(1);
  }

  @Test
  void classifiesOnlyFailuresThatWereCertainlyNotApplied() {
    assertThat(Retrier.isTransient(new ClientException(new ConnectException("refused")))).isTrue();
    assertThat(Retrier.isTransient(new ClientStatusException(Status.RESOURCE_EXHAUSTED, null)))
        .isTrue();
    assertThat(Retrier.isTransient(new ClientHttpException(429, "Too Many Requests"))).isTrue();
    assertThat(Retrier.isTransient(new ClientStatusException(Status.DEADLINE_EXCEEDED, null)))
        .isFalse();
    assertThat(Retrier.isTransient(new ClientHttpException(504, "Gateway Timeout"))).isFalse();
    assertThat(Retrier.isTransient(new IllegalStateException("bug"))).isFalse();
  }
}
