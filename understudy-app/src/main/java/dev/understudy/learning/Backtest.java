package dev.understudy.learning;

import java.util.List;
import java.util.Map;

/**
 * How a challenger would have done on decisions it never saw: it is trained on the older part of
 * the history and scored on the newest part, the same direction in which it will be used.
 *
 * @param trainSize decisions used for training
 * @param testSize newest decisions held back for scoring
 * @param agreement share of non-abstained test predictions that matched the person
 * @param confidentCoverage share of test decisions the challenger was confident about, i.e. the
 *     share that graduation would automate
 * @param confidentAgreement agreement on exactly those confident decisions
 */
public record Backtest(int trainSize, int testSize, double agreement, double confidentCoverage, double confidentAgreement) {

  /**
   * @param chronological past decisions, oldest first
   * @throws IllegalArgumentException when there are too few decisions to hold any back
   */
  public static Backtest run(
      DecisionTreeLearner learner,
      List<Example> chronological,
      List<String> features,
      Map<String, Range> limits,
      double holdoutFraction,
      double minConfidence) {
    int testSize = (int) Math.round(chronological.size() * holdoutFraction);
    int trainSize = chronological.size() - testSize;
    if (testSize < 1 || trainSize < 1) {
      throw new IllegalArgumentException("Too few decisions to backtest: " + chronological.size());
    }
    DecisionTree tree = learner.fit(chronological.subList(0, trainSize), features, limits);
    List<Example> test = chronological.subList(trainSize, chronological.size());

    int predicted = 0;
    int agreed = 0;
    int confident = 0;
    int confidentAgreed = 0;
    for (Example example : test) {
      var verdict = tree.predict(example.features());
      if (verdict.isEmpty()) {
        continue;
      }
      boolean match = verdict.get().label().equals(example.label());
      predicted++;
      agreed += match ? 1 : 0;
      if (verdict.get().confidence() >= minConfidence) {
        confident++;
        confidentAgreed += match ? 1 : 0;
      }
    }
    return new Backtest(
        trainSize, testSize, ratio(agreed, predicted), ratio(confident, testSize), ratio(confidentAgreed, confident));
  }

  private static double ratio(int part, int whole) {
    return whole == 0 ? 0 : (double) part / whole;
  }
}
