package dev.understudy.routing;

import static dev.understudy.dmn.DmnExporter.OUTPUT_CONFIDENCE;
import static dev.understudy.dmn.DmnExporter.OUTPUT_DECISION;
import static dev.understudy.dmn.DmnExporter.OUTPUT_RULE;

import dev.understudy.challenger.Challenger;
import dev.understudy.challenger.ChallengerService;
import dev.understudy.challenger.ChallengerStatus;
import dev.understudy.config.UnderstudyProperties;
import dev.understudy.domain.TaskRef;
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
  private final RandomGenerator random;

  /** {@link Random} is thread-safe, which matters because job workers handle jobs concurrently. */
  @Autowired
  public RoutingService(ChallengerService challengers, RoutingRepository routings, UnderstudyProperties properties) {
    this(challengers, routings, properties, new Random());
  }

  RoutingService(
      ChallengerService challengers, RoutingRepository routings, UnderstudyProperties properties, RandomGenerator random) {
    this.challengers = challengers;
    this.routings = routings;
    this.properties = properties;
    this.random = random;
  }

  /**
   * @param challengerVersion the version the generated process was built from
   * @param understudyResult the DMN result {@code {decision, confidence, rule}}, or null if absent
   */
  @Transactional
  public RouteDecision route(TaskRef task, int challengerVersion, long processInstanceKey, Object understudyResult) {
    RouteDecision decision = decide(task, challengerVersion, understudyResult);
    routings.insert(task, challengerVersion, processInstanceKey, decision);
    log.debug("Routed process instance {} of {} to {}: {}", processInstanceKey, task, decision.route(), decision.reason());
    return decision;
  }

  public Map<Route, Long> counts(TaskRef task) {
    return routings.counts(task);
  }

  private RouteDecision decide(TaskRef task, int challengerVersion, Object understudyResult) {
    Optional<Challenger> current = challengers.current(task);
    if (current.isEmpty()) {
      return RouteDecision.human("no challenger", null);
    }
    Challenger challenger = current.get();
    if (challenger.version() != challengerVersion) {
      return RouteDecision.human(
          "process built from v%d, current challenger is v%d".formatted(challengerVersion, challenger.version()), null);
    }
    if (challenger.status() != ChallengerStatus.GRADUATED) {
      return RouteDecision.human("challenger v%d is %s".formatted(challenger.version(), challenger.status()), null);
    }
    if (!(understudyResult instanceof Map<?, ?> result)) {
      return RouteDecision.human("no challenger result", null);
    }
    Double confidence = result.get(OUTPUT_CONFIDENCE) instanceof Number number ? number.doubleValue() : null;
    if (result.get(OUTPUT_DECISION) == null) {
      return RouteDecision.human("challenger abstained: " + result.get(OUTPUT_RULE), confidence);
    }
    double minConfidence = properties.graduation().minConfidence();
    if (confidence == null || confidence < minConfidence) {
      return RouteDecision.human("confidence below %s".formatted(minConfidence), confidence);
    }
    if (random.nextDouble() < properties.graduation().humanSampleRate()) {
      return RouteDecision.human("audit sample", confidence);
    }
    return new RouteDecision(Route.AUTO, "confident, rule " + result.get(OUTPUT_RULE), confidence);
  }
}
