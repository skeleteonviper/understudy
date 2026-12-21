package dev.understudy.capture;

import dev.understudy.challenger.ShadowService;
import dev.understudy.config.UnderstudyProperties;
import dev.understudy.config.UnderstudyProperties.TaskPolicy;
import dev.understudy.domain.Literal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Turns user task lifecycle events into observations and shadow predictions.
 *
 * <p>Every user task is recorded, with or without a policy: task volumes and handling times are
 * what show which tasks are worth automating. Inputs and decisions are only stored for tasks with
 * a policy, and only the variables that policy allow-lists; so is the person who decided.
 */
@Service
public class CaptureService {

  private static final Logger log = LoggerFactory.getLogger(CaptureService.class);

  private final ObservationRepository observations;
  private final PendingTextRepository pendingTexts;
  private final ShadowService shadow;
  private final UnderstudyProperties properties;

  public CaptureService(
      ObservationRepository observations,
      PendingTextRepository pendingTexts,
      ShadowService shadow,
      UnderstudyProperties properties) {
    this.observations = observations;
    this.pendingTexts = pendingTexts;
    this.shadow = shadow;
    this.properties = properties;
  }

  @Transactional
  public void record(TaskEvent event) {
    Optional<TaskPolicy> policy = properties.policy(event.task());
    Map<String, Object> inputs = policy.map(p -> inputs(p, event.variables())).orElse(Map.of());
    switch (event.lifecycle()) {
      case CREATING -> {
        if (observations.open(event, inputs) && policy.isPresent()) {
          Map<String, Object> texts = unreadTexts(policy.get(), event.variables());
          if (texts.isEmpty()) {
            shadow.predict(event.task(), event.userTaskKey(), inputs);
          } else {
            pendingTexts.add(event.userTaskKey(), event.task(), texts); // predicted once the text is read
          }
        }
      }
      case COMPLETING -> {
        String outcome = policy.flatMap(p -> outcome(p, event)).orElse(null);
        observations.decide(policy.isPresent() ? event : event.withoutActor(), inputs, outcome);
        if (outcome != null) {
          shadow.score(event.task(), event.userTaskKey(), outcome);
        }
      }
      case CANCELING -> observations.cancel(event);
    }
  }

  /** The allow-listed inputs that are set, in policy order. */
  private static Map<String, Object> inputs(TaskPolicy policy, Map<String, Object> variables) {
    Map<String, Object> inputs = new LinkedHashMap<>();
    policy.features().stream()
        .filter(variables::containsKey)
        .forEach(name -> inputs.put(name, variables.get(name)));
    return inputs;
  }

  /** The texts still to be read. In a graduated process the read step has already set the answers. */
  private static Map<String, Object> unreadTexts(TaskPolicy policy, Map<String, Object> variables) {
    Map<String, Object> texts = new LinkedHashMap<>();
    policy.readings().forEach((name, reading) -> {
      if (variables.get(name) == null && variables.get(reading.from()) instanceof String text) {
        texts.put(reading.from(), text);
      }
    });
    return texts;
  }

  private static Optional<String> outcome(TaskPolicy policy, TaskEvent event) {
    Optional<String> outcome = Literal.of(policy.outcomes(), event.variables());
    if (outcome.isEmpty()) {
      log.warn("User task {} of {} completed without a text, number or boolean in {}; "
              + "it is recorded without a decision and not used for learning",
          event.userTaskKey(), event.task(), policy.outcomes());
    }
    return outcome;
  }
}
