package dev.understudy.graduation;

import dev.understudy.challenger.Challenger;
import dev.understudy.challenger.ChallengerService;
import dev.understudy.challenger.ChallengerStatus;
import dev.understudy.config.UnderstudyProperties;
import dev.understudy.config.UnderstudyProperties.TaskPolicy;
import dev.understudy.domain.TaskRef;
import dev.understudy.routing.RoutingService;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Notices when somebody deploys another version of a process with a graduated decision. Its evidence was
 * gathered in the approved process, so the decision is paused, and people decide, until an operator confirms
 * that it still fits. Deploying the approved model again lifts the pause by itself.
 *
 * <p>It sees process models only. A changed job worker, or a changed decision table elsewhere, is invisible here.
 *
 * <p>Every replica runs this schedule; the database lets only one of them record a pause.
 */
@Component
public class ProcessWatcher {

  private static final Logger log = LoggerFactory.getLogger(ProcessWatcher.class);

  private final ChallengerService challengers;
  private final GraduationService graduation;
  private final ProcessDefinitionSource definitions;
  private final RoutingService routing;
  private final UnderstudyProperties properties;

  /** The last version seen per task: a deployed version never changes, so its model is read only once. */
  private final Map<TaskRef, ProcessDefinitionSource.Deployed> seen = new ConcurrentHashMap<>();

  public ProcessWatcher(
      ChallengerService challengers,
      GraduationService graduation,
      ProcessDefinitionSource definitions,
      RoutingService routing,
      UnderstudyProperties properties) {
    this.challengers = challengers;
    this.graduation = graduation;
    this.definitions = definitions;
    this.routing = routing;
    this.properties = properties;
  }

  /** One task that cannot be checked never keeps the others from being checked. */
  @Scheduled(fixedDelayString = "${understudy.graduation.process-check-interval:PT30S}")
  public void checkProcesses() {
    for (TaskPolicy policy : properties.tasks()) {
      TaskRef task = policy.ref();
      try {
        challengers.current(task)
            .filter(current -> current.status() == ChallengerStatus.GRADUATED)
            .ifPresent(this::check);
      } catch (RuntimeException e) {
        log.warn("Could not check whether the process of {} changed: {}", task, e.toString());
      }
    }
  }

  private void check(Challenger challenger) {
    TaskRef task = challenger.task();
    ProcessDefinitionSource.Deployed latest = definitions.latest(task, seen.get(task));
    seen.put(task, latest);
    if (!graduation.callsDecision(latest.xml(), task)) {
      // Expected until the proposal is deployed; after that somebody deployed a model without it.
      if (routing.routedSince(task, challenger.version(), challenger.statusChangedAt())) {
        challengers.pause(challenger, latest.version(),
            "process version %d does not use the graduated decision; demote, graduate again and deploy"
                .formatted(latest.version()));
      }
      return;
    }
    List<String> changes = graduation.approvedProcess(challenger).changesTo(ProcessModel.of(latest.xml()));
    if (!changes.isEmpty()) {
      challengers.pause(challenger, latest.version(), "process version %d differs from the approved one: %s"
          .formatted(latest.version(), String.join(", ", changes)));
    } else if (challenger.pause() != null) {
      challengers.resume(challenger, "process version %d does what was approved".formatted(latest.version()));
    }
  }
}
