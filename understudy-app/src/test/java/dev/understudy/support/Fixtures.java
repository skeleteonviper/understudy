package dev.understudy.support;

import dev.understudy.challenger.Challenger;
import dev.understudy.challenger.ChallengerStatus;
import dev.understudy.config.UnderstudyProperties;
import dev.understudy.config.UnderstudyProperties.Graduation;
import dev.understudy.config.UnderstudyProperties.Learning;
import dev.understudy.config.UnderstudyProperties.TaskPolicy;
import dev.understudy.config.UnderstudyProperties.Workers;
import dev.understudy.domain.TaskRef;
import dev.understudy.learning.Backtest;
import dev.understudy.learning.DecisionTree;
import dev.understudy.learning.DecisionTree.Condition;
import dev.understudy.learning.DecisionTree.Node;
import dev.understudy.learning.FeatureType;
import dev.understudy.metrics.UnderstudyMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Path;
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
  public static final Graduation GRADUATION = new Graduation(0.9, 0.95, 10, 0.05, 0.9, 10);

  private Fixtures() {}

  public static UnderstudyProperties properties() {
    return new UnderstudyProperties(
        new Workers("understudy-capture", "understudy-route"),
        List.of(new TaskPolicy(TASK.processId(), TASK.elementId(), List.of("claimAmount", "claimType"), OUTCOME)),
        new Learning(3, 2, 10, 0.2, Duration.ofSeconds(30)),
        GRADUATION,
        Path.of("target", "understudy-output"));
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
    return new Challenger(version, TASK, version, status, null, tree(), new Backtest(40, 10, 1, 0.8, 1), now, now);
  }
}
