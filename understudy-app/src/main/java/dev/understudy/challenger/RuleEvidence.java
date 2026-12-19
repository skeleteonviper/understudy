package dev.understudy.challenger;

/**
 * What people's checks say about one learned rule.
 *
 * @param ruleId the rule, e.g. R3
 * @param decisions confident predictions of this rule that a person checked
 * @param agreed of those, the ones that matched the person or that a review found right
 * @param automated whether the rule may decide on its own once the challenger is graduated
 */
public record RuleEvidence(String ruleId, long decisions, long agreed, boolean automated) {}
