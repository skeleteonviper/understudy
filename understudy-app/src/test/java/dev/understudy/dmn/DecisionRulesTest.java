package dev.understudy.dmn;

import static org.assertj.core.api.Assertions.assertThat;

import dev.understudy.dmn.DecisionRules.Input;
import dev.understudy.dmn.DecisionRules.Rule;
import dev.understudy.learning.DecisionTree;
import dev.understudy.learning.DecisionTree.Condition;
import dev.understudy.learning.DecisionTree.Node;
import dev.understudy.learning.FeatureType;
import dev.understudy.learning.Range;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class DecisionRulesTest {

  @Test
  void mergesNestedNumericSplitsIntoRanges() {
    // amount < 1000 ? (amount < 250.5 ? R1 : R2) : (amount < 10000000 ? R3 : R4)
    Node root = split("amount", 1000,
        split("amount", 250.5, leaf("R1", "\"LOW\""), leaf("R2", "\"MID\"")),
        split("amount", 1e7, leaf("R3", "\"HIGH\""), leaf("R4", "\"HUGE\"")));

    DecisionRules rules = DecisionRules.from(tree(root, "amount", FeatureType.NUMBER));

    assertThat(rules.rules()).extracting(Rule::tests).containsExactly(
        List.of("< 250.5"),
        List.of("[250.5..1000["),
        List.of("[1000..10000000["),
        List.of(">= 10000000"));
  }

  @Test
  void writesNegativeAndFractionalThresholdsWithoutExponents() {
    Node root = split("delta", -2.5, leaf("R1", "\"DOWN\""), split("delta", 0.000001, leaf("R2", "\"FLAT\""), leaf("R3", "\"UP\"")));

    assertThat(DecisionRules.from(tree(root, "delta", FeatureType.NUMBER)).rules()).extracting(Rule::tests).containsExactly(
        List.of("< -2.5"), List.of("[-2.5..0.000001["), List.of(">= 0.000001"));
  }

  @Test
  void turnsCategoricalSplitsIntoEqualsAndNoneOf() {
    Node root = new Node.Split("country", new Condition.EqualTo("\"DE\""), leaf("R1", "\"A\""),
        new Node.Split("country", new Condition.EqualTo("\"US\""), leaf("R2", "\"B\""), leaf("R3", "\"C\"")));

    assertThat(DecisionRules.from(tree(root, "country", FeatureType.STRING)).rules()).extracting(Rule::tests).containsExactly(
        List.of("\"DE\""), List.of("\"US\""), List.of("not(\"DE\", \"US\")"));
  }

  @Test
  void leavesInputsAPathDoesNotTestUnconstrainedInInputOrder() {
    // Split order (vip, then amount) differs from the input order (amount, vip).
    Node root = new Node.Split("vip", new Condition.EqualTo("true"), leaf("R1", "\"APPROVE\""),
        split("amount", 100, leaf("R2", "\"APPROVE\""), leaf("R3", "\"REVIEW\"")));
    Map<String, FeatureType> features = new LinkedHashMap<>();
    features.put("amount", FeatureType.NUMBER);
    features.put("vip", FeatureType.BOOLEAN);

    DecisionRules rules = DecisionRules.from(new DecisionTree(features, root, 90));

    assertThat(rules.inputs()).containsExactly(new Input("amount", "number", null, null, null), new Input("vip", "boolean", null, null, null));
    assertThat(rules.rules()).containsExactly(
        new Rule("R1", List.of(DecisionRules.ANY, "true"), "\"APPROVE\"", 0.75, 30),
        new Rule("R2", List.of("< 100", "not(true)"), "\"APPROVE\"", 0.75, 30),
        new Rule("R3", List.of(">= 100", "not(true)"), "\"REVIEW\"", 0.75, 30));
  }

  @ParameterizedTest(name = "''{0}'' -> {1}")
  @CsvSource(delimiter = '|', value = {
      "amount|amount",
      "_private1|_private1",
      "order amount|`order amount`",
      "customer-tier|`customer-tier`",
      "a.b|`a.b`",
      "1st|`1st`",
      "größe|`größe`",
      "null|`null`",
      "true|`true`",
      "and|`and`",
      "in|`in`",
      "nullable|nullable"
  })
  void quotesUnusualVariableNamesAndKeywordsWithBackticks(String name, String expression) {
    assertThat(new Input(name, "number", null, null, null).expression()).isEqualTo(expression);
  }

  @ParameterizedTest
  @CsvSource({"number", "string", "boolean"})
  void missingTestMatchesAnythingThatIsNotOfTheColumnType(String feelType) {
    assertThat(new Input("x", feelType, null, null, null).missingTest()).isEqualTo("not(? instance of " + feelType + ")");
  }

  @ParameterizedTest(name = "{0}, {1} -> {2}")
  @CsvSource(nullValues = "NULL", value = {
      "'\"A\"', '\"B\"', string",
      "1, 2.5, number",
      "true, false, boolean",
      "'\"A\"', 2, NULL",
      "'\"true\"', true, NULL"
  })
  void outputTypeIsSetOnlyWhenAllOutcomesShareOne(String first, String second, String outputType) {
    Node root = split("x", 1, leaf("R1", first), leaf("R2", second));

    assertThat(DecisionRules.from(tree(root, "x", FeatureType.NUMBER)).outputType()).isEqualTo(outputType);
  }

  @Test
  void singleLeafTreeHasNoInputsAndOneUnconditionalRule() {
    DecisionRules rules = DecisionRules.from(new DecisionTree(Map.of(), leaf("R1", "\"APPROVE\""), 30));

    assertThat(rules.inputs()).isEmpty();
    assertThat(rules.outputType()).isEqualTo("string");
    assertThat(rules.rules()).containsExactly(new Rule("R1", List.of(), "\"APPROVE\"", 0.75, 30));
  }

  private static DecisionTree tree(Node root, String feature, FeatureType type) {
    return new DecisionTree(Map.of(feature, type), root, 100);
  }

  private static Node split(String feature, double threshold, Node match, Node otherwise) {
    return new Node.Split(feature, new Condition.LessThan(threshold), match, otherwise);
  }

  private static Node.Leaf leaf(String ruleId, String label) {
    return new Node.Leaf(ruleId, label, 30, 0.75);
  }

  @Test
  void guardsAgainstValuesOutsideTheFamiliarRange() {
    assertThat(new Input("amount", "number", new Range(50.0, 9000.5), null, null).missingTest())
        .isEqualTo("not(? instance of number and ? >= 50 and ? <= 9000.5)");
  }

  @Test
  void guardsAgainstCategoriesNeverSeen() {
    assertThat(new Input("type", "string", null, List.of("\"GLASS\"", "\"THEFT\""), null).missingTest())
        .isEqualTo("not(? instance of string and list contains([\"GLASS\", \"THEFT\"], ?))");
  }

  @Test
  void aMissingInputCountsAsThePolicysValue() {
    assertThat(new Input("priorClaims", "number", null, null, "0").expression())
        .isEqualTo("if priorClaims = null then 0 else priorClaims");
  }
}
