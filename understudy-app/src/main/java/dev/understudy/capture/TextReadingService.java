package dev.understudy.capture;

import dev.understudy.capture.ObservationRepository.Observed;
import dev.understudy.capture.PendingTextRepository.PendingText;
import dev.understudy.challenger.ShadowService;
import dev.understudy.config.UnderstudyProperties;
import dev.understudy.config.UnderstudyProperties.TaskPolicy;
import dev.understudy.metrics.UnderstudyMetrics;
import dev.understudy.reader.ReaderException;
import dev.understudy.reader.Reading;
import dev.understudy.reader.TextReader;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Reads the free text of observed tasks in the background, so a slow model never delays a person's task, and then
 * makes the shadow prediction. The model never sees the person's decision, so the prediction stays honest even when
 * the person was faster.
 */
@Component
public class TextReadingService {

  private static final Logger log = LoggerFactory.getLogger(TextReadingService.class);
  private static final int MAX_ATTEMPTS = 5;

  private final PendingTextRepository pending;
  private final ObservationRepository observations;
  private final ShadowService shadow;
  private final TextReader reader;
  private final UnderstudyProperties properties;
  private final UnderstudyMetrics metrics;
  private final TransactionTemplate transactions;

  public TextReadingService(
      PendingTextRepository pending,
      ObservationRepository observations,
      ShadowService shadow,
      TextReader reader,
      UnderstudyProperties properties,
      UnderstudyMetrics metrics,
      TransactionTemplate transactions) {
    this.pending = pending;
    this.observations = observations;
    this.shadow = shadow;
    this.reader = reader;
    this.properties = properties;
    this.metrics = metrics;
    this.transactions = transactions;
  }

  @Scheduled(fixedDelayString = "${understudy.reader.interval:PT2S}")
  public void readPending() {
    int parallel = properties.reader().parallel();
    List<PendingText> claimed;
    do {
      claimed = pending.claim(parallel, properties.reader().timeout().multipliedBy(2));
      try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
        claimed.forEach(text -> workers.execute(() -> read(text)));
      }
    } while (claimed.size() == parallel);
  }

  private void read(PendingText text) {
    Map<String, Reading> readings = properties.policy(text.task()).map(TaskPolicy::readings).orElse(Map.of());
    try {
      finish(text, reader.read(readings, text.texts()));
      metrics.read(text.task(), true);
    } catch (ReaderException e) {
      metrics.read(text.task(), false);
      if (text.attempts() < MAX_ATTEMPTS) {
        log.warn("Reading the text of user task {} failed, will retry: {}", text.userTaskKey(), e.getMessage());
        return;
      }
      log.error("Reading the text of user task {} failed {} times, giving up: {}",
          text.userTaskKey(), MAX_ATTEMPTS, e.getMessage());
      finish(text, Map.of());
    } catch (RuntimeException e) {
      log.error("Storing the answers for user task {} failed, will retry", text.userTaskKey(), e);
    }
  }

  /**
   * Completes the observation and predicts. The observation's row lock orders this against the person's completion:
   * whichever comes second sees the other's result, so every prediction is scored exactly once.
   */
  private void finish(PendingText text, Map<String, String> answers) {
    transactions.executeWithoutResult(transaction -> {
      Observed observed = observations.addInputs(text.userTaskKey(), answers);
      if (!pending.remove(text.userTaskKey())) {
        transaction.setRollbackOnly();
        return;
      }
      shadow.predict(text.task(), text.userTaskKey(), observed.inputs());
      if (observed.outcome() != null) {
        shadow.score(text.task(), text.userTaskKey(), observed.outcome());
      }
    });
  }
}
