package dev.understudy.challenger;

import dev.understudy.capture.ObservationRepository;
import dev.understudy.config.CurrentUser.Actor;
import dev.understudy.config.CurrentUser;
import dev.understudy.config.UnderstudyProperties;
import dev.understudy.config.UnderstudyProperties.Graduation;
import dev.understudy.config.UnderstudyProperties.Learning;
import dev.understudy.config.UnderstudyProperties.TaskPolicy;
import dev.understudy.domain.BusyException;
import dev.understudy.domain.ConflictException;
import dev.understudy.domain.Literal;
import dev.understudy.domain.NotFoundException;
import dev.understudy.domain.TaskRef;
import dev.understudy.learning.Backtest;
import dev.understudy.learning.DecisionTree;
import dev.understudy.learning.DecisionTreeLearner;
import dev.understudy.learning.Example;
import dev.understudy.metrics.UnderstudyMetrics;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Semaphore;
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
  private final Semaphore training = new Semaphore(1);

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

  /** One version of the task's challengers, retired or not. */
  public Optional<Challenger> challenger(TaskRef task, int version) {
    return challengers.version(task, version);
  }

  /**
   * Learns a new challenger version from the decisions recorded so far (the newest {@link
   * Learning#maxTrainingDecisions()}), or since the policy's learn-from date, and puts it in shadow mode. The backtest trains on the older decisions and scores the
   * newest ones, so the reported numbers describe how the model does on decisions it has not seen.
   *
   * @throws NotFoundException when the task has no policy
   * @throws ConflictException when the current challenger is graduated, there is too little data, or
   *     a concurrent training (on any node) changed the task's challengers meanwhile
   * @throws BusyException when this node is training another challenger
   */
  @Transactional
  public Challenger train(TaskRef task) {
    TaskPolicy policy = policy(task);
    Optional<Challenger> previous = challengers.current(task);
    if (previous.filter(challenger -> challenger.status() == ChallengerStatus.GRADUATED).isPresent()) {
      throw new ConflictException(
          "Challenger v%d of %s is graduated: demote before retraining".formatted(previous.get().version(), task));
    }
    Learned learned = learn(task, policy);
    int version = challengers.nextVersion(task);
    previous.ifPresent(old -> challengers.updateStatus(old, ChallengerStatus.RETIRED, "replaced by v" + version));
    return save(task, version, policy, learned)
        .orElseThrow(() -> new ConflictException(
            "Challenger v%d of %s was just trained by another request".formatted(version, task)));
  }

  /**
   * Trains the task's first challenger, unless it already has one. Every node's scheduler may call
   * this at the same moment: only version 1 is ever inserted, never a replacement, and the database
   * accepts it once, so a node that loses the race neither creates a second challenger nor retires
   * the one just trained.
   *
   * @return the new challenger, or empty when the task already had one or another node trained it first
   * @throws NotFoundException when the task has no policy
   * @throws ConflictException when there is too little data to learn from
   */
  @Transactional
  public Optional<Challenger> trainFirst(TaskRef task) {
    TaskPolicy policy = policy(task);
    if (challengers.nextVersion(task) != 1) {
      return Optional.empty();
    }
    return save(task, 1, policy, learn(task, policy));
  }

  private TaskPolicy policy(TaskRef task) {
    return properties.policy(task)
        .orElseThrow(() -> new NotFoundException("No Understudy policy is configured for " + task));
  }

  /** One training at a time: each holds up to the largest allowed number of decisions in memory. */
  private Learned learn(TaskRef task, TaskPolicy policy) {
    if (!training.tryAcquire()) {
      throw new BusyException("Another challenger is being trained; try again when it is done");
    }
    try {
      return learnAlone(task, policy);
    } finally {
      training.release();
    }
  }

  private Learned learnAlone(TaskRef task, TaskPolicy policy) {
    Learning learning = properties.learning();
    List<Example> examples = observations.decidedExamples(task, policy.learnFrom(), learning.maxTrainingDecisions()).stream()
        .filter(example -> hasOutcomesOf(policy, example.label()))
        .map(example -> new Example(DecisionTree.filled(example.features(), policy.whenMissing()), example.label()))
        .toList();
    List<String> unknown = policy.peopleOnly().stream()
        .filter(reserved -> examples.stream().noneMatch(example -> Literal.holds(example.label(), reserved))).toList();
    if (!unknown.isEmpty()) {
      log.warn("people-only of {} names {}, which nobody has decided yet: check the spelling", task, unknown);
    }
    if (examples.size() < learning.minTrainingDecisions()) {
      throw new ConflictException("%s has %d decided tasks%s; training needs at least %d".formatted(task, examples.size(),
          policy.learnFrom() == null ? "" : " since " + policy.learnFrom(), learning.minTrainingDecisions()));
    }
    DecisionTreeLearner learner = new DecisionTreeLearner(learning.maxDepth(), learning.minSamplesLeaf());
    try {
      Backtest backtest = Backtest.run(
          learner, examples, policy.features(), policy.limits(), learning.holdoutFraction(),
          properties.graduation().minConfidence());
      DecisionTree tree = learner.fit(examples, policy.features(), policy.limits()).whenMissing(policy.whenMissing());
      return new Learned(tree, backtest, examples.size());
    } catch (IllegalArgumentException unlearnable) {
      throw new ConflictException("Cannot learn a challenger for %s: %s".formatted(task, unlearnable.getMessage()));
    }
  }

  /** Empty when a concurrent training already claimed the version. */
  private Optional<Challenger> save(TaskRef task, int version, TaskPolicy policy, Learned learned) {
    DecisionTree tree = learned.tree();
    Backtest backtest = learned.backtest();
    Optional<Challenger> trained = challengers.insert(
        task, version, tree, backtest, properties.readerOf(task), policy.learnFrom(), policy.fingerprint(),
        "trained on %d decisions".formatted(learned.examples()));
    trained.ifPresent(challenger -> {
      metrics.trained(task);
      log.info(
          "Trained challenger v{} of {} on {} decisions: {} rules over {}; backtest on the newest {}: agreement {},"
              + " confident coverage {}, confident agreement {}",
          version, task, learned.examples(), tree.leaves().size(), tree.features().keySet(), backtest.testSize(),
          percent(backtest.agreement()), percent(backtest.confidentCoverage()), percent(backtest.confidentAgreement()));
    });
    return trained;
  }

  /** Agreement over every shadow and audit decision since the challenger was trained. */
  public AgreementStats liveStats(Challenger challenger) {
    return predictions.stats(challenger.id(), properties.graduation().minConfidence());
  }

  /**
   * Agreement over the most recent confident decisions people checked: the drift window. After a demotion it starts
   * empty, because decisions from before it, reviewed or not, cannot show that the cause is gone.
   */
  public AgreementStats recentStats(Challenger challenger) {
    Graduation graduation = properties.graduation();
    Instant after = challenger.status() == ChallengerStatus.DEMOTED ? challenger.statusChangedAt() : Instant.EPOCH;
    return predictions.recentConfidentStats(
        challenger.id(), graduation.minConfidence(), graduation.driftWindow(), after);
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
    if (live.confident() > 0 && live.provenAgreement() < graduation.provenAgreement()) {
      blockers.add("%d of %d agreed, which proves only %s agreement; %s must be proven"
          .formatted(live.confidentAgreed(), live.confident(), percent(live.provenAgreement()),
              percent(graduation.provenAgreement())));
    }
    if (readerChanged(challenger)) {
      blockers.add("the language model or its questions changed since training; train a new challenger");
    }
    if (learningRestarted(challenger)) {
      blockers.add("learn-from changed since training; train a new challenger");
    }
    if (outcomesChanged(challenger)) {
      blockers.add("the outcome variables changed since training; train a new challenger");
    }
    if (policyChanged(challenger)) {
      blockers.add("the policy's inputs, outcome, limits or when-missing changed since training; train a new challenger");
    }
    long unreviewed = predictions.unreviewed(challenger.id(), graduation.minConfidence());
    if (unreviewed > 0) {
      blockers.add("%d confident disagreements need a second person's review".formatted(unreviewed));
    }
    if (live.confident() > 0 && ruleEvidence(challenger).stream().noneMatch(RuleEvidence::automated)) {
      blockers.add("no single rule may decide on its own yet: each needs %d checked decisions at %s agreement"
          .formatted(graduation.minRuleDecisions(), percent(graduation.agreementThreshold())));
    }
    if (challenger.status() == ChallengerStatus.DEMOTED) {
      // Lifetime numbers still include the good months before the drift; only fresh evidence counts.
      AgreementStats recent = recentStats(challenger);
      if (recent.confident() < graduation.driftWindow()
          || recent.confidentAgreement() < graduation.agreementThreshold()) {
        blockers.add("demoted: the last %d confident decisions since then must reach the %s threshold (now %d at %s)"
            .formatted(graduation.driftWindow(), percent(graduation.agreementThreshold()),
                recent.confident(), percent(recent.confidentAgreement())));
      }
    }
    return Readiness.of(blockers);
  }

  /**
   * The evidence for every rule, and whether it may decide on its own. A rule earns that by itself: a strong
   * overall score cannot hide a weak rule, and a rule whose audited cases go wrong loses it again.
   */
  public List<RuleEvidence> ruleEvidence(Challenger challenger) {
    Graduation graduation = properties.graduation();
    Map<String, long[]> counts = predictions.ruleCounts(challenger.id(), graduation.minConfidence());
    Optional<TaskPolicy> policy = properties.policy(challenger.task());
    return challenger.tree().leaves().stream()
        .map(leaf -> {
          long[] checked = counts.getOrDefault(leaf.ruleId(), new long[2]);
          boolean automated = leaf.confidence() >= graduation.minConfidence()
              && policy.isPresent() && !policy.get().isForPeople(leaf.label())
              && checked[0] >= graduation.minRuleDecisions()
              && checked[1] >= graduation.agreementThreshold() * checked[0];
          return new RuleEvidence(leaf.ruleId(), checked[0], checked[1], automated);
        })
        .toList();
  }

  /** How many different people made the decisions that its confident predictions were checked against. */
  public long deciders(Challenger challenger) {
    return predictions.deciders(challenger.id(), properties.graduation().minConfidence());
  }

  /**
   * Records a second person's judgement on a disagreement. It is final, so evidence cannot be adjusted later.
   *
   * @throws NotFoundException when the current challenger has no such disagreement
   * @throws ConflictException when it was already reviewed, or the reviewer took the decision in question
   */
  @Transactional
  public void review(TaskRef task, long userTaskKey, Review review, String note) {
    Challenger challenger = challengers.current(task)
        .orElseThrow(() -> new NotFoundException("No challenger has been trained for " + task));
    String person = predictions.disagreeingPerson(challenger.id(), userTaskKey)
        .orElseThrow(() -> new NotFoundException("Challenger v%d of %s has no disagreement on user task %d"
            .formatted(challenger.version(), task, userTaskKey)));
    Actor reviewer = CurrentUser.actor();
    if (CurrentUser.is(person)) {
      throw new ConflictException("%s took this decision; another person must review it".formatted(reviewer.name()));
    }
    if (person.isBlank() && properties.graduation().fourEyes()) {
      throw new ConflictException(("Camunda named nobody for user task %d, so nobody can be shown to be a second person; "
          + "assign the task before it is completed").formatted(userTaskKey));
    }
    if (!predictions.review(challenger.id(), userTaskKey, review, note, reviewer)) {
      throw new ConflictException("The disagreement on user task %d is already reviewed".formatted(userTaskKey));
    }
    log.info("{} reviewed the disagreement on user task {} of {}: {} was right", reviewer.name(), userTaskKey, task, review);
  }

  /** Whether another language model or other questions now produce its text inputs: its evidence is then void. */
  public boolean readerChanged(Challenger challenger) {
    return !Objects.equals(challenger.reader(), properties.readerOf(challenger.task()));
  }

  /**
   * Whether the policy's learn-from date is another one than it was trained with: it may then hold rules from
   * decisions that no longer count.
   */
  public boolean learningRestarted(Challenger challenger) {
    return !Objects.equals(challenger.learnFrom(), learnFrom(challenger.task()));
  }

  /** Whether the policy's decision is made of other variables than the ones it learned to set. */
  public boolean outcomesChanged(Challenger challenger) {
    return properties.policy(challenger.task())
        .filter(policy -> !challenger.tree().leaves().stream().allMatch(leaf -> hasOutcomesOf(policy, leaf.label())))
        .isPresent();
  }

  /**
   * Whether the policy's inputs, limits or when-missing are others than the ones training built into it: a limit that
   * was tightened since would otherwise never reach the cases it decides.
   */
  public boolean policyChanged(Challenger challenger) {
    return properties.policy(challenger.task())
        .filter(policy -> challenger.policy() == null
            ? challenger.tree().contradicts(policy.features(), policy.limits(), policy.whenMissing())
            : !challenger.policy().equals(policy.fingerprint()))
        .isPresent();
  }

  private static boolean hasOutcomesOf(TaskPolicy policy, String decision) {
    Set<String> names = policy.outcomes().size() == 1 ? Set.of() : Set.copyOf(policy.outcomes());
    return Literal.names(decision).equals(names);
  }

  private Instant learnFrom(TaskRef task) {
    return properties.policy(task).map(TaskPolicy::learnFrom).orElse(null);
  }

  /** The process model the challenger's graduation was approved for, if it is known. */
  public Optional<Map<String, String>> approvedProcess(Challenger challenger) {
    return challengers.approvedProcess(challenger);
  }

  public void approveProcess(Challenger challenger, Map<String, String> process) {
    challengers.approveProcess(challenger, process);
  }

  /** The generated child process an operator confirmed; empty while only the stored proposal's is approved. */
  public Optional<Map<String, String>> approvedChild(Challenger challenger) {
    return challengers.approvedChild(challenger);
  }

  /** @param child null when only the one of the stored proposal is approved */
  public void approveChild(Challenger challenger, Map<String, String> child) {
    challengers.approveChild(challenger, child);
  }

  /** Its processes were just compared with the approved ones. */
  public void processChecked(Challenger challenger) {
    challengers.processChecked(challenger);
  }

  /** Since when nobody knows whether its processes changed: the last check, or its graduation when that is newer. */
  public Instant processCheckedAt(Challenger challenger) {
    return challengers.processCheckedAt(challenger).filter(checked -> checked.isAfter(challenger.statusChangedAt()))
        .orElse(challenger.statusChangedAt());
  }

  /** Sends every case to people until {@link #resume}, without touching the evidence or the graduation. */
  @Transactional
  public void pause(Challenger challenger, int processVersion, String reason) {
    if (challengers.pause(challenger, new Challenger.Pause(processVersion, reason))) {
      log.warn("Paused challenger v{} of {}; people decide every case: {}", challenger.version(), challenger.task(), reason);
    }
  }

  /**
   * Ends the pause of the given challenger as the caller read it.
   *
   * @return false when it is not paused for that reason (any more)
   */
  @Transactional
  public boolean resume(Challenger challenger, String reason) {
    boolean resumed = challengers.resume(challenger, reason);
    if (resumed) {
      log.info("Challenger v{} of {} decides again: {}", challenger.version(), challenger.task(), reason);
    }
    return resumed;
  }

  /** Whether the signed-in person brought the challenger into its present status, e.g. graduated it. */
  public boolean statusChangedByCurrentUser(Challenger challenger) {
    return challengers.statusChangedBy(challenger).filter(Actor::isCurrentUser).isPresent();
  }

  /** Whether the signed-in person reviewed any of its disagreements since it came into its present status. */
  public boolean reviewedByCurrentUser(Challenger challenger) {
    return predictions.reviewersSince(challenger.id(), challenger.statusChangedAt()).stream().anyMatch(Actor::isCurrentUser);
  }

  /** Adds an event that is no change of status, e.g. a deployment, with the signed-in person to the history. */
  public void recordEvent(Challenger challenger, String event) {
    challengers.recordEvent(challenger, event);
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

  /** Cases where the challenger and the person disagreed; those that need a review come first. */
  public List<Disagreement> disagreements(Challenger challenger, int limit) {
    return predictions.disagreements(challenger.id(), properties.graduation().minConfidence(), limit);
  }

  /** Formats a ratio such as 0.931 as {@code 93.1%}, independent of the server's locale. */
  static String percent(double ratio) {
    return String.format(Locale.ROOT, "%.1f%%", ratio * 100);
  }

  /** A freshly learned model and the number of decisions it was learned from. */
  private record Learned(DecisionTree tree, Backtest backtest, int examples) {}
}
