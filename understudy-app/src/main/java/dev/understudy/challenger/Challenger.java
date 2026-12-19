package dev.understudy.challenger;

import dev.understudy.domain.TaskRef;
import dev.understudy.learning.Backtest;
import dev.understudy.learning.DecisionTree;
import java.time.Instant;

/**
 * One trained version of a task's challenger model, with its status and backtest.
 *
 * @param reader the language model and questions its text inputs come from, or null when it reads no text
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
    Instant statusChangedAt) {

  /** DMN decision id used for every version of this task's challenger. */
  public String decisionId() {
    return "understudy_" + task.slug();
  }
}
