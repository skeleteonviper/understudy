package dev.understudy.learning;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.within;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class BacktestTest {

  private static final DecisionTreeLearner LEARNER = new DecisionTreeLearner(5, 1);
  private static final List<String> FEATURES = List.of("x");

  @ParameterizedTest(name = "{0} decisions, holdout {1} -> train {2}, test {3}")
  @CsvSource({"100, 0.2, 80, 20", "10, 0.25, 7, 3", "2, 0.5, 1, 1", "7, 0.1, 6, 1"})
  void holdsBackTheNewestDecisions(int size, double holdout, int trainSize, int testSize) {
    Backtest backtest = Backtest.run(LEARNER, history(size), FEATURES, Map.of(), holdout, 0.5);

    assertThat(backtest.trainSize()).isEqualTo(trainSize);
    assertThat(backtest.testSize()).isEqualTo(testSize);
  }

  /**
   * Training (oldest 24): x < 5 -> A, otherwise B; both leaves have confidence (12 + 1) / (12 + 2).
   * Newest 4: agree, agree, disagree, abstain (x missing).
   */
  @Test
  void scoresOnlyTheHeldBackDecisions() {
    List<Example> history = new ArrayList<>();
    for (int x : new int[] {0, 1, 2, 3, 0, 1, 2, 3, 0, 1, 2, 3}) {
      history.add(example(x, "A"));
    }
    for (int x : new int[] {6, 7, 8, 9, 6, 7, 8, 9, 6, 7, 8, 9}) {
      history.add(example(x, "B"));
    }
    history.add(example(1, "A"));
    history.add(example(8, "B"));
    history.add(example(2, "B"));
    history.add(new Example(Map.of(), "\"A\""));

    Backtest confident = Backtest.run(LEARNER, history, FEATURES, Map.of(), 4.0 / 28, 0.8);
    Backtest strict = Backtest.run(LEARNER, history, FEATURES, Map.of(), 4.0 / 28, 0.95);

    assertThat(confident.trainSize()).isEqualTo(24);
    assertThat(confident.agreement()).isCloseTo(2.0 / 3, within(1e-12));
    assertThat(confident.confidentCoverage()).isCloseTo(3.0 / 4, within(1e-12));
    assertThat(confident.confidentAgreement()).isCloseTo(2.0 / 3, within(1e-12));
    assertThat(strict.agreement()).isCloseTo(2.0 / 3, within(1e-12));
    assertThat(strict.confidentCoverage()).isZero();
    assertThat(strict.confidentAgreement()).isZero();
  }

  @ParameterizedTest(name = "{0} decisions, holdout {1}")
  @CsvSource({"1, 0.2", "4, 0.1", "2, 0.99", "5, 1.0"})
  void failsWhenNothingCanBeHeldBackOrNothingIsLeftToTrainOn(int size, double holdout) {
    assertThatIllegalArgumentException().isThrownBy(() -> Backtest.run(LEARNER, history(size), FEATURES, Map.of(), holdout, 0.5));
  }

  private static List<Example> history(int size) {
    List<Example> history = new ArrayList<>();
    for (int i = 0; i < size; i++) {
      history.add(example(i, i % 2 == 0 ? "A" : "B"));
    }
    return history;
  }

  private static Example example(int x, String label) {
    return new Example(Map.of("x", x), "\"" + label + "\"");
  }
}
