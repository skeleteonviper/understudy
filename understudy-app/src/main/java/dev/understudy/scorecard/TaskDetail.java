package dev.understudy.scorecard;

import dev.understudy.challenger.Disagreement;
import dev.understudy.challenger.RuleEvidence;
import dev.understudy.config.UnderstudyProperties;
import dev.understudy.config.UnderstudyProperties.TaskPolicy;
import dev.understudy.dmn.DecisionRules;
import java.util.List;

/**
 * One task in depth: its scorecard, the thresholds it is measured against, the rules its
 * challenger would apply and the latest cases where the challenger and a person disagreed. This is
 * what a reviewer reads before approving a graduation.
 *
 * @param policy the task's policy, or null when it is not configured
 * @param minTrainingDecisions decisions needed before the first challenger is trained
 * @param thresholds the graduation and drift thresholds the challenger must meet
 * @param rules the challenger's rules, exactly as they would be exported to DMN, or null without one
 * @param deciders how many different people made the decisions its confident predictions were checked against; one
 *     person who supplied all of the evidence stands out
 * @param disagreements recent disagreements, newest first
 */
public record TaskDetail(
    TaskScorecard scorecard,
    TaskPolicy policy,
    int minTrainingDecisions,
    UnderstudyProperties.Graduation thresholds,
    DecisionRules rules,
    List<RuleEvidence> ruleEvidence,
    long deciders,
    List<Disagreement> disagreements) {

  public TaskDetail {
    ruleEvidence = List.copyOf(ruleEvidence);
    disagreements = List.copyOf(disagreements);
  }
}
