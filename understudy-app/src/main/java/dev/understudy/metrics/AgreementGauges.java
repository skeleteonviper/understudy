package dev.understudy.metrics;

import dev.understudy.challenger.AgreementStats;
import dev.understudy.challenger.Challenger;
import dev.understudy.challenger.ChallengerService;
import dev.understudy.config.UnderstudyProperties;
import dev.understudy.config.UnderstudyProperties.TaskPolicy;
import dev.understudy.domain.TaskRef;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.ToDoubleFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Agreement and coverage of each configured task's current challenger, as gauges.
 *
 * <p>The numbers come from database aggregates, so they are refreshed on a fixed schedule and a
 * scrape only reads the last snapshot: scraping often, or from several Prometheus servers, adds no
 * database load. A value is NaN while there is nothing to measure (no challenger, or no decisions
 * yet), so alert rules on it stay quiet instead of firing on a meaningless 0.
 */
@Component
public class AgreementGauges {

  static final String AGREEMENT = "understudy.challenger.agreement";
  static final String COVERAGE = "understudy.challenger.coverage";

  /** How often the snapshot is refreshed; agreement moves with people's decisions, not by the second. */
  static final long REFRESH_SECONDS = 60;

  private static final Logger log = LoggerFactory.getLogger(AgreementGauges.class);

  /** One task's numbers; NaN where there is nothing to measure. */
  record Snapshot(double agreement, double recentAgreement, double coverage) {
    static final Snapshot NONE = new Snapshot(Double.NaN, Double.NaN, Double.NaN);
  }

  private final ChallengerService challengers;
  private final Map<TaskRef, Snapshot> snapshots = new ConcurrentHashMap<>();

  public AgreementGauges(ChallengerService challengers, UnderstudyProperties properties, MeterRegistry registry) {
    this.challengers = challengers;
    for (TaskPolicy policy : properties.tasks()) {
      TaskRef task = policy.ref();
      Tags tags = UnderstudyMetrics.tags(task);
      snapshots.put(task, Snapshot.NONE);
      register(registry, AGREEMENT, tags.and("window", "lifetime"), task, Snapshot::agreement,
          "Confident agreement of the current challenger with people since it was trained");
      register(registry, AGREEMENT, tags.and("window", "recent"), task, Snapshot::recentAgreement,
          "Confident agreement of the current challenger over the drift window");
      register(registry, COVERAGE, tags, task, Snapshot::coverage,
          "Share of decided tasks the current challenger was confident about");
    }
  }

  /** One task failing to load keeps its last values and never stops the others from refreshing. */
  @Scheduled(fixedDelay = REFRESH_SECONDS, timeUnit = TimeUnit.SECONDS)
  public void refresh() {
    for (TaskRef task : snapshots.keySet()) {
      try {
        snapshots.put(task, challengers.current(task).map(this::snapshot).orElse(Snapshot.NONE));
      } catch (RuntimeException e) {
        log.warn("Could not refresh the agreement metrics of {}: {}", task, e.getMessage());
      }
    }
  }

  private Snapshot snapshot(Challenger challenger) {
    AgreementStats live = challengers.liveStats(challenger);
    AgreementStats recent = challengers.recentStats(challenger);
    return new Snapshot(
        live.confident() == 0 ? Double.NaN : live.confidentAgreement(),
        recent.confident() == 0 ? Double.NaN : recent.confidentAgreement(),
        live.scored() == 0 ? Double.NaN : live.coverage());
  }

  private void register(
      MeterRegistry registry, String name, Tags tags, TaskRef task, ToDoubleFunction<Snapshot> value, String description) {
    Gauge.builder(name, snapshots, all -> value.applyAsDouble(all.get(task)))
        .description(description)
        .baseUnit("ratio")
        .tags(tags)
        .register(registry);
  }
}
