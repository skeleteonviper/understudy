package dev.understudy.support;

import dev.understudy.challenger.Challenger;
import dev.understudy.challenger.ChallengerStatus;
import dev.understudy.config.UnderstudyProperties;
import dev.understudy.config.UnderstudyProperties.Git;
import dev.understudy.config.UnderstudyProperties.Graduation;
import dev.understudy.config.UnderstudyProperties.Learning;
import dev.understudy.config.UnderstudyProperties.Reader;
import dev.understudy.config.UnderstudyProperties.TaskPolicy;
import dev.understudy.config.UnderstudyProperties.Workers;
import dev.understudy.domain.TaskRef;
import dev.understudy.learning.Backtest;
import dev.understudy.learning.DecisionTree;
import dev.understudy.learning.DecisionTree.Condition;
import dev.understudy.learning.DecisionTree.Node;
import dev.understudy.learning.FeatureType;
import dev.understudy.metrics.UnderstudyMetrics;
import dev.understudy.reader.Reading;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Shared test data: one claim triage task with a policy, its settings and a small learned tree. */
public final class Fixtures {

  public static final TaskRef TASK = new TaskRef("claim-triage", "triage-claim");
  public static final String OUTCOME = "triageDecision";
  public static final String APPROVE = "\"APPROVE\"";
  public static final String REVIEW = "\"REVIEW\"";

  /** Graduation needs 10 confident shadow decisions at 95% agreement; drift is judged over 10. */
  public static final Graduation GRADUATION = new Graduation(0.9, 0.95, 10, 0.05, 0.9, 10, 0.7, 1, false, Duration.ofSeconds(30), Duration.ofHours(1));

  private static final Git NO_GIT = new Git("", "", "main", "", "");

  private Fixtures() {}

  public static UnderstudyProperties properties() {
    return new UnderstudyProperties(
        new Workers("understudy-capture", "understudy-route", "understudy-read", List.of(TaskRef.DEFAULT_TENANT), true, Duration.ofSeconds(30)),
        List.of(new TaskPolicy(TASK.processId(), TASK.elementId(), List.of("claimAmount", "claimType"), OUTCOME,
            List.of(), Map.of(), Map.of(), Map.of("claimType", "OTHER"), null, null, null)),
        new Learning(3, 2, 10, 1000, 0.2, Duration.ofSeconds(30)),
        GRADUATION,
        new Reader("", "", "", "", Duration.ofSeconds(5), 20_000, 4),
        NO_GIT,
        null);
  }

  public static final Map<String, Reading> READINGS =
      Map.of("injury", new Reading("description", "Does the text mention an injury?", List.of("YES", "NO")));

  /** The same task, with an injury question answered from the claim's description by the given model. */
  public static UnderstudyProperties readingProperties(String modelUrl) {
    UnderstudyProperties plain = properties();
    return new UnderstudyProperties(
        plain.workers(),
        List.of(new TaskPolicy(
            TASK.processId(), TASK.elementId(), List.of("claimAmount"), OUTCOME, List.of(), Map.of(), READINGS, Map.of(),
            null, null, null)),
        plain.learning(),
        plain.graduation(),
        new Reader(modelUrl, "test-model", "test-key", "none", Duration.ofSeconds(5), 20_000, 4),
        NO_GIT,
        null);
  }

  /** Metrics into a registry of their own, for tests that do not look at them. */
  public static UnderstudyMetrics metrics() {
    return metrics(new SimpleMeterRegistry());
  }

  public static UnderstudyMetrics metrics(MeterRegistry registry) {
    return new UnderstudyMetrics(registry, properties());
  }

  /** Claims under 1000 are approved with confidence 0.95, larger ones reviewed with confidence 0.6. */
  public static DecisionTree tree() {
    return new DecisionTree(
        Map.of("claimAmount", FeatureType.NUMBER),
        new Node.Split(
            "claimAmount",
            new Condition.LessThan(1000),
            new Node.Leaf("R1", APPROVE, 40, 0.95),
            new Node.Leaf("R2", REVIEW, 10, 0.6)),
        50);
  }

  public static Challenger challenger(int version, ChallengerStatus status) {
    Instant now = Instant.now();
    return new Challenger(version, TASK, version, status, null, tree(), new Backtest(40, 10, 1, 0.8, 1), null, now, now, null, null, null);
  }
}
