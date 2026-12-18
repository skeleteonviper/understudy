package dev.understudy.learning;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.understudy.learning.DecisionTree.Condition;
import dev.understudy.learning.DecisionTree.Node;
import dev.understudy.learning.DecisionTree.Verdict;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.json.JsonMapper;

class DecisionTreeTest {

  /** vip == true -> R1; otherwise amount < 100 -> R2, else R3. */
  private static final DecisionTree TREE = new DecisionTree(
      orderedTypes("vip", FeatureType.BOOLEAN, "amount", FeatureType.NUMBER),
      new Node.Split(
          "vip",
          new Condition.EqualTo("true"),
          new Node.Leaf("R1", "\"APPROVE\"", 40, 0.95),
          new Node.Split(
              "amount",
              new Condition.LessThan(100.5),
              new Node.Leaf("R2", "\"APPROVE\"", 30, 0.9),
              new Node.Leaf("R3", "\"REVIEW\"", 30, 0.8))),
      100);

  static Stream<Arguments> completeInputs() {
    return Stream.of(
        Arguments.of(true, 5000, "R1"),
        Arguments.of(false, 100, "R2"),
        Arguments.of(false, 100L, "R2"),
        Arguments.of(false, 100.49, "R2"),
        Arguments.of(false, new BigDecimal("100.5"), "R3"),
        Arguments.of(false, 100.5, "R3"),
        Arguments.of(false, -1, "R2"));
  }

  @ParameterizedTest(name = "vip={0}, amount={1} -> {2}")
  @MethodSource("completeInputs")
  void followsTheTreeForCompleteInputsOfAnyNumericType(boolean vip, Object amount, String rule) {
    assertThat(TREE.predict(Map.of("vip", vip, "amount", amount))).map(Verdict::ruleId).contains(rule);
  }

  @Test
  void returnsLabelConfidenceAndRuleOfTheLeaf() {
    assertThat(TREE.predict(Map.of("vip", false, "amount", 500)))
        .contains(new Verdict("\"REVIEW\"", 0.8, "R3"));
  }

  static Stream<Map<String, Object>> incompleteInputs() {
    Map<String, Object> nullAmount = new HashMap<>();
    nullAmount.put("vip", true);
    nullAmount.put("amount", null);
    return Stream.of(
        Map.of(),
        Map.of("vip", true),
        Map.of("amount", 10),
        nullAmount,
        Map.of("vip", "true", "amount", 10),
        Map.of("vip", 1, "amount", 10),
        Map.of("vip", false, "amount", "10"),
        Map.of("vip", false, "amount", true),
        Map.of("vip", false, "amount", List.of(10)),
        Map.of("vip", false, "amount", Map.of("value", 10)));
  }

  @ParameterizedTest
  @MethodSource("incompleteInputs")
  void abstainsWhenAnyUsedInputIsMissingOrMistypedEvenIfItsBranchIsNotTaken(Map<String, Object> inputs) {
    assertThat(TREE.predict(inputs)).isEmpty();
  }

  @Test
  void ignoresInputsTheTreeDoesNotUse() {
    assertThat(TREE.predict(Map.of("vip", true, "amount", 1, "comment", List.of(), "country", 42)))
        .map(Verdict::ruleId)
        .contains("R1");
  }

  @Test
  void survivesAJsonRoundTripWithPolymorphicNodesAndConditions() {
    JsonMapper json = JsonMapper.builder().build();

    String text = json.writeValueAsString(TREE);
    DecisionTree restored = json.readValue(text, DecisionTree.class);

    assertThat(restored).isEqualTo(TREE);
    assertThat(restored.features()).containsExactly(
        Map.entry("vip", FeatureType.BOOLEAN), Map.entry("amount", FeatureType.NUMBER));
    assertThat(text).contains("\"node\":\"split\"", "\"node\":\"leaf\"", "\"test\":\"equalTo\"", "\"test\":\"lessThan\"");
  }

  @Test
  void featuresAreImmutable() {
    Map<String, FeatureType> features = new HashMap<>(Map.of("amount", FeatureType.NUMBER));
    DecisionTree tree = new DecisionTree(features, new Node.Leaf("R1", "\"A\"", 1, 1), 1);
    features.clear();

    assertThat(tree.features()).containsOnlyKeys("amount");
    assertThatThrownBy(() -> tree.features().clear())
        .isInstanceOf(UnsupportedOperationException.class);
  }

  private static Map<String, FeatureType> orderedTypes(String first, FeatureType firstType, String second, FeatureType secondType) {
    Map<String, FeatureType> types = new LinkedHashMap<>();
    types.put(first, firstType);
    types.put(second, secondType);
    return types;
  }
}
