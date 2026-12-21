package dev.understudy.scorecard;

import dev.understudy.capture.ObservationRepository;
import dev.understudy.capture.ObservationRepository.Volume;
import dev.understudy.challenger.Challenger;
import dev.understudy.challenger.ChallengerService;
import dev.understudy.challenger.ChallengerStatus;
import dev.understudy.challenger.Readiness;
import dev.understudy.config.UnderstudyProperties;
import dev.understudy.config.UnderstudyProperties.TaskPolicy;
import dev.understudy.dmn.DecisionRules;
import dev.understudy.domain.NotFoundException;
import dev.understudy.domain.TaskRef;
import dev.understudy.routing.RoutingService;
import dev.understudy.scorecard.TaskScorecard.Agreement;
import dev.understudy.scorecard.TaskScorecard.ChallengerView;
import dev.understudy.scorecard.TaskScorecard.Routing;
import dev.understudy.scorecard.TaskScorecard.Stage;
import java.time.Duration;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * Builds the scorecards that show which user tasks are worth automating and how far each one is.
 *
 * <p>It only reads. Every threshold decision (is a challenger ready, what blocks it) is asked of
 * {@link ChallengerService}, so the dashboard can never disagree with what graduation enforces.
 * Volumes of all tasks come from a single query; the remaining queries are a handful per task, and
 * the number of tasks is bounded by the processes people actually work on.
 */
@Service
public class ScorecardService {

  /** Recent decisions the median handling time is taken over. */
  static final int HANDLING_TIME_SAMPLE = 100;

  /** Recent disagreements shown in a task's detail. */
  static final int DISAGREEMENT_LIMIT = 20;

  private final ObservationRepository observations;
  private final ChallengerService challengers;
  private final RoutingService routing;
  private final UnderstudyProperties properties;

  public ScorecardService(
      ObservationRepository observations,
      ChallengerService challengers,
      RoutingService routing,
      UnderstudyProperties properties) {
    this.observations = observations;
    this.challengers = challengers;
    this.routing = routing;
    this.properties = properties;
  }

  /** Every task ever observed or configured: configured tasks first, then by decided volume. */
  public List<TaskScorecard> all() {
    Map<TaskRef, Volume> volumes = observations.volumes();
    Set<TaskRef> tasks = new LinkedHashSet<>();
    properties.tasks().forEach(policy -> tasks.add(policy.ref()));
    tasks.addAll(volumes.keySet());
    return tasks.stream()
        .map(task -> scorecard(task, volumes.getOrDefault(task, Volume.NONE), challengers.current(task)))
        .sorted(Comparator.comparing(TaskScorecard::configured).reversed()
            .thenComparing(scorecard -> scorecard.volume().decided(), Comparator.reverseOrder())
            .thenComparing(scorecard -> scorecard.task().toString()))
        .toList();
  }

  /**
   * @throws NotFoundException when the task is neither configured nor ever observed
   */
  public TaskDetail detail(TaskRef task) {
    Optional<TaskPolicy> policy = properties.policy(task);
    Volume volume = observations.volumes().get(task);
    Optional<Challenger> challenger = challengers.current(task);
    if (policy.isEmpty() && volume == null && challenger.isEmpty()) {
      throw new NotFoundException("Understudy has never seen user task " + task + " and has no policy for it");
    }
    return new TaskDetail(
        scorecard(task, volume == null ? Volume.NONE : volume, challenger),
        policy.orElse(null),
        properties.learning().minTrainingDecisions(),
        properties.graduation(),
        challenger.map(current -> DecisionRules.from(current.tree())).orElse(null),
        challenger.map(challengers::ruleEvidence).orElse(List.of()),
        challenger.map(challengers::deciders).orElse(0L),
        challenger.map(current -> challengers.disagreements(current, DISAGREEMENT_LIMIT)).orElse(List.of()));
  }

  private TaskScorecard scorecard(TaskRef task, Volume volume, Optional<Challenger> current) {
    boolean configured = properties.policy(task).isPresent();
    TaskScorecard.Volume handled = new TaskScorecard.Volume(
        volume.open(), volume.decided(), volume.canceled(), medianHandlingSeconds(task, volume));
    Routing routed = Routing.of(routing.counts(task));
    if (current.isEmpty()) {
      Stage stage = configured ? Stage.COLLECTING : Stage.NOT_CONFIGURED;
      return new TaskScorecard(
          task, configured, stage, handled, null, null, null, routed, null, collectingStep(task, configured));
    }
    Challenger challenger = current.get();
    Readiness readiness = challengers.readiness(challenger);
    Stage stage = challenger.pause() == null ? stage(challenger.status(), readiness) : Stage.PAUSED;
    boolean everGraduated = challenger.status() == ChallengerStatus.GRADUATED
        || challenger.status() == ChallengerStatus.DEMOTED;
    return new TaskScorecard(
        task,
        configured,
        stage,
        handled,
        ChallengerView.of(challenger),
        Agreement.of(challengers.liveStats(challenger)),
        everGraduated ? Agreement.of(challengers.recentStats(challenger)) : null,
        routed,
        readiness,
        challengerStep(stage, challenger, readiness, routed));
  }

  private static Stage stage(ChallengerStatus status, Readiness readiness) {
    return switch (status) {
      case SHADOW -> readiness.ready() ? Stage.READY : Stage.SHADOW;
      case GRADUATED -> Stage.GRADUATED;
      case DEMOTED -> Stage.DEMOTED;
      case RETIRED -> throw new IllegalStateException("A retired challenger is never current");
    };
  }

  private String collectingStep(TaskRef task, boolean configured) {
    if (!configured) {
      return "Not configured: add a policy for this task to start learning";
    }
    long decided = observations.countDecided(
        task, properties.policy(task).map(TaskPolicy::learnFrom).orElse(null));
    int needed = properties.learning().minTrainingDecisions();
    return decided < needed
        ? "Collecting decisions: %d of %d needed to train".formatted(decided, needed)
        : "Training the first challenger: %d decisions collected".formatted(decided);
  }

  private static String challengerStep(Stage stage, Challenger challenger, Readiness readiness, Routing routed) {
    return switch (stage) {
      case READY -> "Ready to graduate";
      case SHADOW -> "In shadow: " + readiness.blockers().getFirst();
      case GRADUATED -> routed.total() == 0
          ? "Graduated: deploy the generated models to start automating"
          : "Graduated: %s automated".formatted(percent(routed.automationRate()));
      case PAUSED -> "Paused, people decide: " + challenger.pause().reason();
      case DEMOTED -> challenger.statusReason() == null ? "Demoted" : "Demoted: " + challenger.statusReason();
      case COLLECTING, NOT_CONFIGURED -> throw new IllegalStateException(stage + " has no challenger");
    };
  }

  private Long medianHandlingSeconds(TaskRef task, Volume volume) {
    if (volume.decided() == 0) {
      return null;
    }
    List<Duration> times = observations.recentHandlingTimes(task, HANDLING_TIME_SAMPLE).stream().sorted().toList();
    if (times.isEmpty()) {
      return null;
    }
    int middle = times.size() / 2;
    Duration median = times.size() % 2 == 1 ? times.get(middle) : times.get(middle - 1).plus(times.get(middle)).dividedBy(2);
    return median.toSeconds();
  }

  private static String percent(double ratio) {
    return String.format(Locale.ROOT, "%.0f%%", ratio * 100);
  }
}
