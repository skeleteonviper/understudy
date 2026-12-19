package dev.understudy.metrics;

import static dev.understudy.support.Fixtures.TASK;
import static org.assertj.core.api.Assertions.assertThat;

import dev.understudy.support.Fixtures;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

class UnderstudyMetricsTest {

  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

  @Test
  void startsTheCountersAlertsWatchAtZero() {
    new UnderstudyMetrics(registry, Fixtures.properties());

    assertThat(registry.get(UnderstudyMetrics.CAPTURE_FAILURES).counters())
        .extracting(counter -> counter.getId().getTag("event"))
        .containsExactlyInAnyOrder("creating", "completing", "canceling");
    assertThat(registry.get(UnderstudyMetrics.DEMOTIONS).tags(UnderstudyMetrics.tags(TASK)).counters())
        .extracting(counter -> counter.getId().getTag("trigger"))
        .containsExactlyInAnyOrder("manual", "drift");
    assertThat(registry.getMeters()).allSatisfy(meter -> assertThat(meter.measure().iterator().next().getValue()).isZero());
  }
}
