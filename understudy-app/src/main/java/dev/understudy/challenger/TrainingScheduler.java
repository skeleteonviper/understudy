package dev.understudy.challenger;

import dev.understudy.capture.ObservationRepository;
import dev.understudy.config.UnderstudyProperties;
import dev.understudy.config.UnderstudyProperties.TaskPolicy;
import dev.understudy.domain.ConflictException;
import dev.understudy.domain.TaskRef;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Trains a task's first challenger as soon as enough people have decided it, so shadow mode
 * starts without anyone having to remember to train. Later versions are only trained on request:
 * replacing a challenger that is gathering evidence would reset that evidence.
 */
@Component
public class TrainingScheduler {

  private static final Logger log = LoggerFactory.getLogger(TrainingScheduler.class);

  private final ChallengerService challengers;
  private final ObservationRepository observations;
  private final UnderstudyProperties properties;

  public TrainingScheduler(
      ChallengerService challengers, ObservationRepository observations, UnderstudyProperties properties) {
    this.challengers = challengers;
    this.observations = observations;
    this.properties = properties;
  }

  /** One task failing to train never keeps the others from training. */
  @Scheduled(fixedDelayString = "${understudy.learning.auto-train-interval:PT30S}")
  public void trainFirstChallengers() {
    for (TaskPolicy policy : properties.tasks()) {
      TaskRef task = policy.ref();
      try {
        if (challengers.current(task).isEmpty()
            && observations.countDecided(task) >= properties.learning().minTrainingDecisions()) {
          challengers.train(task);
        }
      } catch (ConflictException notTrainable) {
        log.warn("Could not train the first challenger of {}: {}", task, notTrainable.getMessage());
      } catch (RuntimeException e) {
        log.error("Automatic training of {} failed", task, e);
      }
    }
  }
}
