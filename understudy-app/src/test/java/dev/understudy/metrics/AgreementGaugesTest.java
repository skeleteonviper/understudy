package dev.understudy.metrics;

import static dev.understudy.support.Fixtures.TASK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.understudy.challenger.AgreementStats;
import dev.understudy.challenger.Challenger;
import dev.understudy.challenger.ChallengerService;
import dev.understudy.challenger.ChallengerStatus;
import dev.understudy.support.Fixtures;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class AgreementGaugesTest {

  private final ChallengerService challengers = mock(ChallengerService.class);
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final AgreementGauges gauges = new AgreementGauges(challengers, Fixtures.properties(), registry);
  private final Challenger challenger = Fixtures.challenger(1, ChallengerStatus.GRADUATED);

  @Test
  void isNotANumberUntilThereIsSomethingToMeasure() {
    assertThat(gauge(AgreementGauges.AGREEMENT, "lifetime")).isNaN();
    assertThat(gauge(AgreementGauges.COVERAGE, null)).isNaN();

    when(challengers.current(TASK)).thenReturn(Optional.of(challenger));
    when(challengers.liveStats(challenger)).thenReturn(AgreementStats.NONE);
    when(challengers.recentStats(challenger)).thenReturn(AgreementStats.NONE);
    gauges.refresh();

    assertThat(gauge(AgreementGauges.AGREEMENT, "lifetime")).isNaN();
    assertThat(gauge(AgreementGauges.AGREEMENT, "recent")).isNaN();
    assertThat(gauge(AgreementGauges.COVERAGE, null)).isNaN();
  }

  @Test
  void showsTheCurrentChallengersNumbersAfterARefresh() {
    when(challengers.current(TASK)).thenReturn(Optional.of(challenger));
    when(challengers.liveStats(challenger)).thenReturn(new AgreementStats(20, 2, 16, 10, 9));
    when(challengers.recentStats(challenger)).thenReturn(new AgreementStats(10, 0, 8, 10, 8));

    gauges.refresh();

    assertThat(gauge(AgreementGauges.AGREEMENT, "lifetime")).isEqualTo(0.9);
    assertThat(gauge(AgreementGauges.AGREEMENT, "recent")).isEqualTo(0.8);
    assertThat(gauge(AgreementGauges.COVERAGE, null)).isEqualTo(0.5);
  }

  @Test
  void keepsTheLastNumbersWhenARefreshFails() {
    when(challengers.current(TASK)).thenReturn(Optional.of(challenger));
    when(challengers.liveStats(challenger)).thenReturn(new AgreementStats(20, 2, 16, 10, 9));
    when(challengers.recentStats(challenger)).thenReturn(new AgreementStats(10, 0, 8, 10, 8));
    gauges.refresh();

    when(challengers.current(TASK)).thenThrow(new IllegalStateException("database down"));
    gauges.refresh();

    assertThat(gauge(AgreementGauges.AGREEMENT, "lifetime")).isEqualTo(0.9);
  }

  private double gauge(String name, String window) {
    var search = registry.get(name).tags("process", TASK.processId(), "element", TASK.elementId());
    return (window == null ? search : search.tag("window", window)).gauge().value();
  }
}
