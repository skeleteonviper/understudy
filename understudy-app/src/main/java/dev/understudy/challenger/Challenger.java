package dev.understudy.challenger;

import dev.understudy.config.UnderstudyProperties.TaskPolicy;
import dev.understudy.domain.TaskRef;
import dev.understudy.learning.Backtest;
import dev.understudy.learning.DecisionTree;
import java.time.Instant;

/**
 * One trained version of a task's challenger model, with its status and backtest.
 *
 * @param reader the language model and questions its text inputs come from, or null when it reads no text
 * @param learnFrom the policy's learn-from date when it was trained, or null when it learned from every decision
 * @param pause why it may not decide although it is graduated, or null
 * @param policy the {@link TaskPolicy#fingerprint() fingerprint} of the policy it was trained with, or null when it was
 *     trained before Understudy kept one
 */
public record Challenger(
    long id,
    TaskRef task,
    int version,
    ChallengerStatus status,
    String statusReason,
    DecisionTree tree,
    Backtest backtest,
    String reader,
    Instant createdAt,
    Instant statusChangedAt,
    Instant learnFrom,
    Pause pause,
    String policy) {

  /**
   * Another process model was deployed than the one the graduation was approved for.
   *
   * @param processVersion the version of the process that caused it
   */
  public record Pause(int processVersion, String reason) {}

  /** DMN decision id used for every version of this task's challenger. */
  public String decisionId() {
    return "understudy_" + task.slug();
  }
}
