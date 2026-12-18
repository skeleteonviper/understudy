package dev.understudy.challenger;

import dev.understudy.capture.ObservationRepository;
import dev.understudy.config.UnderstudyProperties;
import dev.understudy.config.UnderstudyProperties.Graduation;
import dev.understudy.config.UnderstudyProperties.Learning;
import dev.understudy.config.UnderstudyProperties.TaskPolicy;
import dev.understudy.domain.ConflictException;
import dev.understudy.domain.NotFoundException;
import dev.understudy.domain.TaskRef;
import dev.understudy.learning.Backtest;
import dev.understudy.learning.DecisionTree;
import dev.understudy.learning.DecisionTreeLearner;
import dev.understudy.learning.Example;
import dev.understudy.metrics.UnderstudyMetrics;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The challenger lifecycle: training, the evidence for graduation, graduation and demotion.
 *
 * <p>Every rule that decides whether a learned model may automate a human decision lives here, so
 * the API, the scheduler and the drift check all apply the same thresholds from {@link
 * UnderstudyProperties.Graduation}.
 */
@Service
public class ChallengerService {

  private static final Logger log = LoggerFactory.getLogger(ChallengerService.class);

  private final ChallengerRepository challengers;
  private final PredictionRepository predictions;
  private final ObservationRepository observations;
  private final UnderstudyProperties properties;
  private final UnderstudyMetrics metrics;

  public ChallengerService(
      ChallengerRepository challengers,
      PredictionRepository predictions,
      ObservationRepository observations,
      UnderstudyProperties properties,
      UnderstudyMetrics metrics) {
    this.challengers = challengers;
    this.predictions = predictions;
    this.observations = observations;
    this.properties = properties;
    this.metrics = metrics;
  }

  /** The task's challenger that is not retired, if one was ever trained. */
  public Optional<Challenger> current(TaskRef task) {
    return challengers.current(task);
  }

  /**
   * Learns a new challenger version from every decision recorded so far and puts it in shadow
   * mode. The backtest trains on the older decisions and scores the newest ones, so the reported
   * numbers describe how the model does on decisions it has not seen.
   *
   * @throws NotFoundException when the task has no policy
   * @throws ConflictException when the current challenger is graduated or there is too little data
   */
  @Transactional
  public Challenger train(TaskRef task) {
    TaskPolicy policy = properties.policy(task)
        .orElseThrow(() -> new NotFoundException("No Understudy policy is configured for " + task));
    Optional<Challenger> previous = challengers.current(task);
    if (previous.filter(challenger -> challenger.status() == ChallengerStatus.GRADUATED).isPresent()) {
      throw new ConflictException(
          "Challenger v%d of %s is graduated: demote before retraining".formatted(previous.get().version(), task));
    }
    Learning learning = properties.learning();
    List<Example> examples = observations.decidedExamples(task);
    if (examples.size() < learning.minTrainingDecisions()) {
      throw new ConflictException("%s has %d decided tasks; training needs at least %d"
          .formatted(task, examples.size(), learning.minTrainingDecisions()));
    }

    DecisionTreeLearner learner = new DecisionTreeLearner(learning.maxDepth(), learning.minSamplesLeaf());
    Backtest backtest;
    DecisionTree tree;
    try {
      backtest = Backtest.run(
          learner, examples, policy.inputs(), learning.holdoutFraction(), properties.graduation().minConfidence());
      tree = learner.fit(examples, policy.inputs());
    } catch (IllegalArgumentException unlearnable) {
      throw new ConflictException("Cannot learn a challenger for %s: %s".formatted(task, unlearnable.getMessage()));
    }

    int version = challengers.nextVersion(task);
    previous.ifPresent(old -> challengers.updateStatus(old, ChallengerStatus.RETIRED, "replaced by v" + version));
    Challenger trained = challengers.insert(task, version, tree, backtest);
    metrics.trained(task);
    log.info(
        "Trained challenger v{} of {} on {} decisions: {} rules over {}; backtest on the newest {}: agreement {},"
            + " confident coverage {}, confident agreement {}",
        version, task, examples.size(), tree.leaves().size(), tree.features().keySet(), backtest.testSize(),
        percent(backtest.agreement()), percent(backtest.confidentCoverage()), percent(backtest.confidentAgreement()));
    return trained;
  }

  /** Agreement over every shadow and audit decision since the challenger was trained. */
  public AgreementStats liveStats(Challenger challenger) {
    return predictions.stats(challenger.id(), properties.graduation().minConfidence());
  }

  /** Agreement over the most recent confident decisions people checked: the drift window. */
  public AgreementStats recentStats(Challenger challenger) {
    Graduation graduation = properties.graduation();
    return predictions.recentConfidentStats(challenger.id(), graduation.minConfidence(), graduation.driftWindow());
  }

  /** What still stands between the challenger and graduation; nothing when it is ready. */
  public Readiness readiness(Challenger challenger) {
    Graduation graduation = properties.graduation();
    List<String> blockers = new ArrayList<>();
    if (challenger.status() != ChallengerStatus.SHADOW && challenger.status() != ChallengerStatus.DEMOTED) {
      blockers.add("challenger is %s; only SHADOW or DEMOTED challengers can graduate".formatted(challenger.status()));
    }
    AgreementStats live = liveStats(challenger);
    long missing = graduation.minShadowDecisions() - live.confident();
    if (missing > 0) {
      blockers.add("needs %d more confident shadow decisions (%d of %d)"
          .formatted(missing, live.confident(), graduation.minShadowDecisions()));
    }
    if (live.confident() > 0 && live.confidentAgreement() < graduation.agreementThreshold()) {
      blockers.add("confident agreement %s is below the %s threshold"
          .formatted(percent(live.confidentAgreement()), percent(graduation.agreementThreshold())));
    }
    if (challenger.status() == ChallengerStatus.DEMOTED) {
      // Lifetime numbers still include the good months before the drift; only fresh evidence counts.
      AgreementStats recent = recentStats(challenger);
      if (recent.confident() < graduation.driftWindow()
          || recent.confidentAgreement() < graduation.agreementThreshold()) {
        blockers.add("demoted: the last %d confident decisions must reach the %s threshold (now %d at %s)"
            .formatted(graduation.driftWindow(), percent(graduation.agreementThreshold()),
                recent.confident(), percent(recent.confidentAgreement())));
      }
    }
    return Readiness.of(blockers);
  }

  /**
   * Allows generated processes to route confident cases to this challenger.
   *
   * @throws ConflictException listing the blockers when the evidence is not sufficient
   */
  @Transactional
  public Challenger markGraduated(Challenger challenger) {
    Readiness readiness = readiness(challenger);
    if (!readiness.ready()) {
      throw new ConflictException(
          "Challenger v%d of %s is not ready to graduate".formatted(challenger.version(), challenger.task()),
          readiness.blockers());
    }
    AgreementStats live = liveStats(challenger);
    Challenger graduated = challengers.updateStatus(challenger, ChallengerStatus.GRADUATED,
        "confident agreement %s over %d shadow decisions".formatted(percent(live.confidentAgreement()), live.confident()));
    metrics.graduated(graduated.task());
    log.info("Graduated challenger v{} of {}: {}", graduated.version(), graduated.task(), graduated.statusReason());
    return graduated;
  }

  /**
   * The kill switch: from now on the route worker sends every case of this task to people. The
   * challenger keeps predicting in shadow, so it can earn graduation again.
   *
   * @throws NotFoundException when the task has no challenger
   * @throws ConflictException when its challenger is not graduated; it does not roll back the
   *     caller's transaction, so a lost race during capture never costs the observation
   */
  @Transactional(noRollbackFor = ConflictException.class)
  public Challenger demote(TaskRef task, String reason) {
    Challenger current = challengers.current(task)
        .orElseThrow(() -> new NotFoundException("No challenger has been trained for " + task));
    if (current.status() != ChallengerStatus.GRADUATED) {
      throw new ConflictException(
          "Challenger v%d of %s is %s; only a graduated challenger can be demoted"
              .formatted(current.version(), task, current.status()));
    }
    Challenger demoted = challengers.updateStatus(current, ChallengerStatus.DEMOTED, reason);
    log.warn("Demoted challenger v{} of {}; every case goes to people again: {}", demoted.version(), task, reason);
    return demoted;
  }

  /** The most recent cases where the challenger and the person disagreed, newest first. */
  public List<Disagreement> disagreements(Challenger challenger, int limit) {
    return predictions.disagreements(challenger.id(), limit);
  }

  /** Formats a ratio such as 0.931 as {@code 93.1%}, independent of the server's locale. */
  static String percent(double ratio) {
    return String.format(Locale.ROOT, "%.1f%%", ratio * 100);
  }
}
