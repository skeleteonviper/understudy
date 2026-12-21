package dev.understudy.learning;

import static dev.understudy.learning.SyntheticData.category;
import static dev.understudy.learning.SyntheticData.flag;
import static dev.understudy.learning.SyntheticData.integer;
import static dev.understudy.learning.SyntheticData.number;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import dev.understudy.learning.DecisionTree.Node;
import dev.understudy.learning.SyntheticData.Scenario;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.json.JsonMapper;

class DecisionTreeLearnerTest {

  /**
   * A clean, known policy over a number, a category and a flag, plus one irrelevant input. Numbers
   * are integers, so every learned threshold falls between two integers and can be exact.
   */
  private static final Scenario POLICY = new Scenario(
      "known policy",
      List.of(integer("amount", 0, 99), category("country", "DE", "IN", "US"), flag("vip"), integer("weekday", 1, 7)),
      inputs -> {
        if ((Boolean) inputs.get("vip")) {
          return "APPROVE";
        }
        double amount = number(inputs, "amount");
        if ("IN".equals(inputs.get("country"))) {
          return amount < 30 ? "APPROVE" : "REVIEW";
        }
        return amount < 60 ? "APPROVE" : "REJECT";
      },
      List.of(),
      0);

  private static final DecisionTreeLearner LEARNER = new DecisionTreeLearner(10, 1);

  @Test
  void recoversAKnownPolicyAndIgnoresIrrelevantInputs() {
    DecisionTree tree = LEARNER.fit(POLICY.examples(3000, 1), POLICY.featureNames());

    assertThat(tree.features()).containsExactly(
        Map.entry("amount", FeatureType.NUMBER),
        Map.entry("country", FeatureType.STRING),
        Map.entry("vip", FeatureType.BOOLEAN));
    assertThat(tree.trainedOn()).isEqualTo(3000);
    Random random = new Random(2);
    for (int i = 0; i < 2000; i++) {
      Map<String, Object> inputs = POLICY.sample(random);
      assertThat(tree.predict(inputs))
          .as("prediction for %s", inputs)
          .hasValueSatisfying(verdict -> assertThat(verdict.label()).isEqualTo(POLICY.decide(inputs, random)));
    }
  }

  @Test
  void occasionalMistakesDoNotBecomeRules() {
    Random random = new Random(5);
    List<Example> history = IntStream.range(0, 400)
        .mapToObj(i -> new Example(
            Map.of("risk", i % 3 == 0 ? "HIGH" : "LOW", "amount", random.nextInt(40_000)),
            (i % 3 == 0) == (random.nextInt(100) >= 4) ? "\"REFER\"" : "\"APPROVE\""))
        .toList();

    DecisionTree tree = new DecisionTreeLearner(5, 5).fit(history, List.of("risk", "amount"));

    assertThat(tree.features()).containsOnlyKeys("risk");
    assertThat(tree.leaves()).hasSize(2).allMatch(leaf -> leaf.confidence() > 0.9);
  }

  @Test
  void learnsTheSameTreeFromTheSameHistory() {
    JsonMapper json = JsonMapper.builder().build();
    List<Example> history = POLICY.examples(500, 3);

    DecisionTree first = LEARNER.fit(history, POLICY.featureNames());
    DecisionTree second = LEARNER.fit(List.copyOf(history), POLICY.featureNames());

    assertThat(second).isEqualTo(first);
    assertThat(json.writeValueAsString(second)).isEqualTo(json.writeValueAsString(first));
  }

  @ParameterizedTest(name = "maxDepth={0}, minSamplesLeaf={1}")
  @CsvSource({"1, 1", "2, 1", "3, 25", "10, 60"})
  void respectsDepthAndLeafSizeLimits(int maxDepth, int minSamplesLeaf) {
    Scenario noisy = new Scenario("noisy", POLICY.features(), POLICY.policy(), List.of("APPROVE", "REVIEW", "REJECT"), 0.2);

    DecisionTree tree = new DecisionTreeLearner(maxDepth, minSamplesLeaf).fit(noisy.examples(1000, 4), noisy.featureNames());

    assertThat(depth(tree.root())).isLessThanOrEqualTo(maxDepth);
    assertThat(tree.leaves()).allSatisfy(leaf -> assertThat(leaf.support()).isGreaterThanOrEqualTo(minSamplesLeaf));
    assertThat(tree.leaves().stream().mapToInt(Node.Leaf::support).sum()).isEqualTo(1000);
  }

  @Test
  void numbersRulesDepthFirstMatchBranchFirst() {
    DecisionTree tree = LEARNER.fit(POLICY.examples(1000, 5), POLICY.featureNames());

    List<String> visited = new ArrayList<>();
    visitDepthFirst(tree.root(), visited);
    List<String> expected = IntStream.rangeClosed(1, visited.size()).mapToObj(i -> "R" + i).toList();

    assertThat(visited).isEqualTo(expected).hasSizeGreaterThan(3);
    assertThat(tree.leaves()).extracting(Node.Leaf::ruleId).isEqualTo(expected);
  }

  @Test
  void leavesOutExamplesWithAMissingOrNullInput() {
    List<Example> history = new ArrayList<>(POLICY.examples(20, 6));
    history.add(new Example(Map.of("country", "DE", "vip", true, "weekday", 1), "\"APPROVE\""));
    Map<String, Object> withNull = new HashMap<>(POLICY.examples(1, 7).getFirst().features());
    withNull.put("vip", null);
    history.add(new Example(withNull, "\"REJECT\""));

    assertThat(LEARNER.fit(history, POLICY.featureNames()).trainedOn()).isEqualTo(20);
  }

  @Test
  void ignoresFeaturesWhoseValuesHaveMixedTypes() {
    // "code" would separate the labels perfectly, but it is sometimes a number and sometimes a string.
    List<Example> history = new ArrayList<>();
    for (int i = 0; i < 40; i++) {
      Object code = i % 2 == 0 ? (Object) i : "C" + i;
      history.add(new Example(Map.of("code", code, "amount", i), i < 20 ? "\"LOW\"" : "\"HIGH\""));
    }

    DecisionTree tree = LEARNER.fit(history, List.of("code", "amount"));

    assertThat(tree.features()).containsOnlyKeys("amount");
    assertThat(tree.trainedOn()).isEqualTo(40);
  }

  @Test
  void ignoresFeaturesThatAreNotScalars() {
    List<Example> history = IntStream.range(0, 40)
        .mapToObj(i -> new Example(Map.of("tags", List.of("a" + i), "amount", i), i < 20 ? "\"LOW\"" : "\"HIGH\""))
        .toList();

    assertThat(LEARNER.fit(history, List.of("tags", "amount")).features()).containsOnlyKeys("amount");
  }

  @Test
  void confidenceIsLaplaceSmoothedAndTiesGoToTheFirstLabel() {
    // Nothing to split on: one leaf over 3 x A and 1 x B, then over 2 x A and 2 x B.
    Node.Leaf majority = singleLeaf("\"A\"", "\"A\"", "\"A\"", "\"B\"");
    Node.Leaf tie = singleLeaf("\"B\"", "\"A\"", "\"B\"", "\"A\"");

    assertThat(majority.label()).isEqualTo("\"A\"");
    assertThat(majority.confidence()).isCloseTo((3 + 1.0) / (4 + 2), within(1e-12));
    assertThat(tie.label()).isEqualTo("\"A\"");
    assertThat(tie.confidence()).isCloseTo((2 + 1.0) / (4 + 2), within(1e-12));
  }

  @Test
  void unanimousHistoryBecomesASingleRuleThatNeedsNoInputs() {
    List<Example> history = POLICY.examples(50, 8).stream()
        .map(example -> new Example(example.features(), "\"APPROVE\""))
        .toList();

    DecisionTree tree = LEARNER.fit(history, POLICY.featureNames());

    assertThat(tree.root()).isEqualTo(new Node.Leaf("R1", "\"APPROVE\"", 50, 1.0));
    assertThat(tree.features()).isEmpty();
    assertThat(tree.predict(Map.of())).hasValue(new DecisionTree.Verdict("\"APPROVE\"", 1.0, "R1"));
  }

  @Test
  void failsWhenNoExampleIsUsable() {
    List<Example> incomplete = List.of(new Example(Map.of("country", "DE"), "\"A\""), new Example(Map.of("amount", 1), "\"B\""));

    assertThatIllegalArgumentException().isThrownBy(() -> LEARNER.fit(incomplete, List.of("amount", "country")));
    assertThatIllegalArgumentException().isThrownBy(() -> LEARNER.fit(List.of(), List.of("amount")));
  }

  @ParameterizedTest(name = "maxDepth={0}, minSamplesLeaf={1}")
  @CsvSource({"0, 1", "1, 0", "-1, 5"})
  void rejectsInvalidLimits(int maxDepth, int minSamplesLeaf) {
    assertThatIllegalArgumentException().isThrownBy(() -> new DecisionTreeLearner(maxDepth, minSamplesLeaf));
  }

  private static Node.Leaf singleLeaf(String... labels) {
    List<Example> history = new ArrayList<>();
    for (String label : labels) {
      history.add(new Example(Map.of("constant", 1), label));
    }
    return (Node.Leaf) LEARNER.fit(history, List.of("constant")).root();
  }

  private static int depth(Node node) {
    return switch (node) {
      case Node.Leaf ignored -> 0;
      case Node.Split split -> 1 + Math.max(depth(split.match()), depth(split.otherwise()));
    };
  }

  private static void visitDepthFirst(Node node, List<String> ruleIds) {
    switch (node) {
      case Node.Leaf leaf -> ruleIds.add(leaf.ruleId());
      case Node.Split split -> {
        visitDepthFirst(split.match(), ruleIds);
        visitDepthFirst(split.otherwise(), ruleIds);
      }
    }
  }

  @Test
  void aMissingInputAbstainsUnlessItCountsAsAValue() {
    DecisionTree tree = new DecisionTree(
        Map.of("claims", FeatureType.NUMBER),
        new Node.Split("claims", new DecisionTree.Condition.LessThan(1),
            new Node.Leaf("R1", "\"A\"", 9, 0.9), new Node.Leaf("R2", "\"B\"", 9, 0.9)), 18);

    assertThat(tree.predict(Map.of())).isEmpty();
    assertThat(tree.whenMissing(Map.of("claims", 0, "unused", 1)).predict(Map.of())).get()
        .extracting(DecisionTree.Verdict::ruleId).isEqualTo("R1");
  }

  @Test
  void abstainsOutsideTheSeenRangeAndThePolicyLimits() {
    List<Example> examples = IntStream.rangeClosed(1, 40)
        .mapToObj(i -> new Example(Map.of("amount", i * 100, "age", i), i <= 20 ? "\"A\"" : "\"B\""))
        .toList();

    DecisionTree tree = new DecisionTreeLearner(1, 5)
        .fit(examples, List.of("amount", "age"), Map.of("age", new Range(null, 30.0)));

    assertThat(tree.predict(Map.of("amount", 100, "age", 5))).isPresent();
    assertThat(tree.predict(Map.of("amount", 99, "age", 5))).as("smaller than anything seen").isEmpty();
    assertThat(tree.predict(Map.of("amount", 4_001, "age", 5))).as("larger than anything seen").isEmpty();
    assertThat(tree.predict(Map.of("amount", 3_500, "age", 31))).as("above the policy's limit").isEmpty();
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new DecisionTreeLearner(1, 5).fit(examples, List.of("amount"), Map.of("typo", new Range(0.0, 1.0))))
        .withMessageContaining("'typo' has a limit");
  }

  @Test
  void ignoresAnInputThatIsNoCategoryAndRefusesDecisionsThatAreNone() {
    List<Example> examples = new ArrayList<>();
    for (int i = 0; i < 10_000; i++) {
      examples.add(new Example(Map.of("amount", i, "customer", "customer-" + i), i < 5000 ? "\"APPROVE\"" : "\"REVIEW\""));
    }
    DecisionTree tree = new DecisionTreeLearner(3, 5).fit(examples, List.of("customer", "amount"));
    assertThat(tree.features()).containsOnlyKeys("amount");

    List<Example> numbers = examples.stream().map(example -> new Example(example.features(), "" + example.features().get("amount"))).toList();
    assertThatThrownBy(() -> new DecisionTreeLearner(3, 5).fit(numbers, List.of("amount")))
        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("10000 different decisions");
  }
}
