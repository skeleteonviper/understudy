package dev.understudy.challenger;

import static dev.understudy.challenger.ChallengerService.percent;

import dev.understudy.config.UnderstudyProperties;
import dev.understudy.config.UnderstudyProperties.Graduation;
import dev.understudy.domain.ConflictException;
import dev.understudy.domain.TaskRef;
import dev.understudy.learning.DecisionTree.Verdict;
import dev.understudy.metrics.UnderstudyMetrics;
import dev.understudy.metrics.UnderstudyMetrics.Demotion;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Shadow mode: the current challenger predicts every new task silently, and its prediction is
 * scored against what the person decides. Nothing here changes how a process runs; it only
 * gathers the evidence graduation depends on.
 *
 * <p>Graduated and demoted challengers keep predicting too. After graduation, people still see the
 * audit sample and every case the challenger is unsure about; scoring the sample is how drift is
 * detected, and a drifting challenger is demoted automatically.
 */
@Service
public class ShadowService {

  private static final Logger log = LoggerFactory.getLogger(ShadowService.class);

  private final ChallengerService challengers;
  private final PredictionRepository predictions;
  private final UnderstudyProperties properties;
  private final UnderstudyMetrics metrics;

  public ShadowService(
      ChallengerService challengers,
      PredictionRepository predictions,
      UnderstudyProperties properties,
      UnderstudyMetrics metrics) {
    this.challengers = challengers;
    this.predictions = predictions;
    this.properties = properties;
    this.metrics = metrics;
  }

  /** Records what the current challenger, if any, would decide for a newly created task. */
  public void predict(TaskRef task, long userTaskKey, Map<String, Object> inputs) {
    challengers.current(task).ifPresent(challenger -> {
      Optional<Verdict> verdict = challenger.tree().predict(inputs);
      if (predictions.save(userTaskKey, challenger.id(), verdict)) {
        metrics.predicted(task, verdict);
      }
    });
  }

  /**
   * Scores the predictions made for a task against the person's decision, then demotes a graduated
   * challenger whose recent sampled agreement has fallen below the demotion threshold.
   *
   * @param outcome the person's decision as a {@link dev.understudy.domain.Literal}
   */
  public void score(TaskRef task, long userTaskKey, String outcome) {
    List<ScoredPrediction> scored = predictions.score(userTaskKey, outcome);
    if (scored.isEmpty()) {
      return;
    }
    scored.forEach(prediction -> metrics.scored(task, prediction));
    challengers.current(task)
        .filter(challenger -> challenger.status() == ChallengerStatus.GRADUATED)
        .ifPresent(this::demoteIfDrifting);
  }

  /** Judges only a full window, so a handful of early samples cannot demote a sound challenger. */
  private void demoteIfDrifting(Challenger challenger) {
    Graduation graduation = properties.graduation();
    AgreementStats recent = challengers.recentStats(challenger);
    if (recent.confident() < graduation.driftWindow()
        || recent.confidentAgreement() >= graduation.demotionThreshold()) {
      return;
    }
    try {
      challengers.demote(challenger.task(),
          "drift: agreement on the last %d audited decisions was %s, below the %s demotion threshold"
              .formatted(recent.confident(), percent(recent.confidentAgreement()), percent(graduation.demotionThreshold())));
      metrics.demoted(challenger.task(), Demotion.DRIFT);
    } catch (ConflictException statusChangedMeanwhile) {
      // Another node demoted or retrained it first; its status change wins and nothing is lost.
      log.info("Drift demotion of {} skipped: {}", challenger.task(), statusChangedMeanwhile.getMessage());
    }
  }
}
