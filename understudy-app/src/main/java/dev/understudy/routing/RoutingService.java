package dev.understudy.routing;

import static dev.understudy.dmn.DmnExporter.OUTPUT_CONFIDENCE;
import static dev.understudy.dmn.DmnExporter.OUTPUT_DECISION;
import static dev.understudy.dmn.DmnExporter.OUTPUT_RULE;

import dev.understudy.challenger.Challenger;
import dev.understudy.challenger.ChallengerService;
import dev.understudy.challenger.ChallengerStatus;
import dev.understudy.config.UnderstudyProperties;
import dev.understudy.domain.Literal;
import dev.understudy.domain.TaskRef;
import dev.understudy.metrics.UnderstudyMetrics;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.random.RandomGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Decides, case by case, whether a graduated task's learned decision may stand or a person must
 * decide. People are the default: a case is automated only when every safeguard passes, so a
 * demoted or replaced challenger (the kill switch) takes effect on the very next case without
 * redeploying any process.
 */
@Service
public class RoutingService {

  private static final Logger log = LoggerFactory.getLogger(RoutingService.class);

  private final ChallengerService challengers;
  private final RoutingRepository routings;
  private final UnderstudyProperties properties;
  private final UnderstudyMetrics metrics;
  private final RandomGenerator random;

  /** {@link Random} is thread-safe, which matters because job workers handle jobs concurrently. */
  @Autowired
  public RoutingService(
      ChallengerService challengers,
      RoutingRepository routings,
      UnderstudyProperties properties,
      UnderstudyMetrics metrics) {
    this(challengers, routings, properties, metrics, new Random());
  }

  RoutingService(
      ChallengerService challengers,
      RoutingRepository routings,
      UnderstudyProperties properties,
      UnderstudyMetrics metrics,
      RandomGenerator random) {
    this.challengers = challengers;
    this.routings = routings;
    this.properties = properties;
    this.metrics = metrics;
    this.random = random;
  }

  /**
   * @param challengerVersion the version the generated process was built from
   * @param understudyResult the DMN result {@code {decision, confidence, rule}}, or null if absent
   * @param jobKey the job that asks. Camunda may hand it out twice, and the case must not be drawn or counted twice
   * @param inputs the case's variables: Understudy decides it again itself, and the result must be the same
   */
  @Transactional
  public RouteDecision route(TaskRef task, int challengerVersion, long processInstanceKey, long jobKey, Object understudyResult,
      Map<String, Object> inputs) {
    RouteDecision decision = decide(task, challengerVersion, understudyResult, inputs);
    routings.insert(task, challengerVersion, processInstanceKey, jobKey, decision);
    metrics.routed(task, decision);
    log.debug("Routed process instance {} of {} to {}: {}", processInstanceKey, task, decision.route(), decision.reason());
    return decision;
  }

  /** The route already given to this job, when Camunda did not take the answer and hands it out again. */
  public Optional<Route> routed(long jobKey) {
    return routings.routeOf(jobKey);
  }

  /** Whether a process asked this challenger version for a route since then, which shows its graduation is deployed. */
  public boolean routedSince(TaskRef task, int challengerVersion, Instant since) {
    return routings.routedSince(task, challengerVersion, since);
  }

  public Map<Route, Long> counts(TaskRef task) {
    return routings.counts(task);
  }

  /**
   * Whether the deployed table decided this case as the challenger does. The process applies the table's result, so a table
   * somebody edited could otherwise automate anything, even cases outside the limits, under the name of a proven rule.
   */
  private static boolean isLearned(Challenger challenger, Map<?, ?> result, Map<String, Object> inputs) {
    return challenger.tree().predict(inputs)
        .filter(own -> own.ruleId().equals(result.get(OUTPUT_RULE)) && Literal.isSame(own.label(), result.get(OUTPUT_DECISION)))
        .isPresent();
  }

  private RouteDecision decide(TaskRef task, int challengerVersion, Object understudyResult, Map<String, Object> inputs) {
    Optional<Challenger> current = challengers.current(task);
    if (current.isEmpty()) {
      return new RouteDecision(RouteCause.NO_CHALLENGER, "no challenger", null);
    }
    Challenger challenger = current.get();
    if (challenger.version() != challengerVersion) {
      return new RouteDecision(RouteCause.STALE_PROCESS,
          "process built from v%d, current challenger is v%d".formatted(challengerVersion, challenger.version()), null);
    }
    if (challenger.status() != ChallengerStatus.GRADUATED) {
      return new RouteDecision(RouteCause.NOT_GRADUATED,
          "challenger v%d is %s".formatted(challenger.version(), challenger.status()), null);
    }
    if (properties.policy(task).isEmpty()) {
      log.warn("{} is graduated but no longer under understudy.tasks; people decide every case until it is", task);
      return new RouteDecision(RouteCause.NO_POLICY, "the task has no policy any more", null);
    }
    if (challenger.pause() != null) {
      return new RouteDecision(RouteCause.PROCESS_CHANGED, challenger.pause().reason(), null);
    }
    if (challengers.learningRestarted(challenger)) {
      return new RouteDecision(RouteCause.LEARNING_RESTARTED, "learn-from changed since training", null);
    }
    if (challengers.outcomesChanged(challenger)) {
      return new RouteDecision(RouteCause.OUTCOMES_CHANGED, "the outcome variables changed since training", null);
    }
    if (challengers.policyChanged(challenger)) {
      return new RouteDecision(RouteCause.POLICY_CHANGED,
          "the policy's inputs, outcome, limits or when-missing changed since training", null);
    }
    if (!(understudyResult instanceof Map<?, ?> result)) {
      return new RouteDecision(RouteCause.NO_RESULT, "no challenger result", null);
    }
    Double confidence = result.get(OUTPUT_CONFIDENCE) instanceof Number number ? number.doubleValue() : null;
    if (result.get(OUTPUT_DECISION) == null) {
      return new RouteDecision(RouteCause.ABSTAINED, "challenger abstained: " + result.get(OUTPUT_RULE), confidence);
    }
    double minConfidence = properties.graduation().minConfidence();
    if (confidence == null || confidence < minConfidence) {
      return new RouteDecision(RouteCause.LOW_CONFIDENCE, "confidence below %s".formatted(minConfidence), confidence);
    }
    if (challengers.readerChanged(challenger)) {
      return new RouteDecision(RouteCause.READER_CHANGED, "the language model or its questions changed", confidence);
    }
    if (challengers.ruleEvidence(challenger).stream()
        .noneMatch(rule -> rule.automated() && rule.ruleId().equals(result.get(OUTPUT_RULE)))) {
      return new RouteDecision(RouteCause.RULE_NOT_ALLOWED,
          "rule %s may not decide on its own".formatted(result.get(OUTPUT_RULE)), confidence);
    }
    if (!isLearned(challenger, result, inputs)) {
      return new RouteDecision(RouteCause.RESULT_CHANGED,
          "the decision table's result is not what the challenger decides", confidence);
    }
    if (random.nextDouble() < properties.graduation().humanSampleRate()) {
      return new RouteDecision(RouteCause.AUDIT_SAMPLE, "audit sample", confidence);
    }
    return new RouteDecision(RouteCause.CONFIDENT, "confident, rule " + result.get(OUTPUT_RULE), confidence);
  }
}
