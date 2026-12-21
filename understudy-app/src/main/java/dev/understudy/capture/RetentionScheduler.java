package dev.understudy.capture;

import dev.understudy.config.UnderstudyProperties;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Blanks the personal parts of old decisions when {@code understudy.retention} is set. Every replica runs it: a row
 * that another one has just blanked is no longer selected.
 */
@Component
public class RetentionScheduler {

  private static final Logger log = LoggerFactory.getLogger(RetentionScheduler.class);

  private final ObservationRepository observations;
  private final UnderstudyProperties properties;

  public RetentionScheduler(ObservationRepository observations, UnderstudyProperties properties) {
    this.observations = observations;
    this.properties = properties;
  }

  @Scheduled(fixedDelay = 1, timeUnit = TimeUnit.HOURS)
  public void forget() {
    if (properties.retention() == null) {
      return;
    }
    int blanked = observations.forgetClosedBefore(Instant.now().minus(properties.retention()));
    if (blanked > 0) {
      log.info("Blanked inputs and user ids of {} tasks closed more than {} ago", blanked, properties.retention());
    }
  }
}
