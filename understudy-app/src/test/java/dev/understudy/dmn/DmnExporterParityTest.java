package dev.understudy.dmn;

import static dev.understudy.learning.SyntheticData.amount;
import static dev.understudy.learning.SyntheticData.category;
import static dev.understudy.learning.SyntheticData.flag;
import static dev.understudy.learning.SyntheticData.integer;
import static dev.understudy.learning.SyntheticData.number;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import dev.understudy.domain.Literal;
import dev.understudy.learning.DecisionTree;
import dev.understudy.learning.DecisionTree.Condition;
import dev.understudy.learning.DecisionTree.Node;
import dev.understudy.learning.DecisionTreeLearner;
import dev.understudy.learning.Example;
import dev.understudy.learning.FeatureType;
import dev.understudy.learning.Range;
import dev.understudy.learning.SyntheticData.Feature;
import dev.understudy.learning.SyntheticData.Scenario;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.Stream;
import org.camunda.bpm.model.dmn.Dmn;
import org.camunda.bpm.model.dmn.DmnModelInstance;
import org.camunda.bpm.model.dmn.HitPolicy;
import org.camunda.bpm.model.dmn.instance.Decision;
import org.camunda.bpm.model.dmn.instance.DecisionTable;
import org.camunda.bpm.model.dmn.instance.Output;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The core safety promise: once graduated, the DMN table that Camunda 8 runs decides exactly like
 * the learned tree -- same decision, confidence and rule, and it abstains exactly when the tree
 * abstains. Checked with the DMN engine embedded in the Zeebe broker, on every training input plus
 * fuzzed inputs that hit thresholds exactly and carry missing, null and mistyped values.
 */
class DmnExporterParityTest {

  private static final String DECISION_ID = "Decision_challenger";
  private static final String DMN_13_NAMESPACE = "https://www.omg.org/spec/DMN/20191111/MODEL/";
  private static final int HISTORY_SIZE = 800;
  private static final int FUZZED_INPUTS = 1500;
  private static final DmnExporter EXPORTER = new DmnExporter();

  private static final List<String> VERDICTS = List.of("APPROVE", "REVIEW", "REJECT");

  /** A synthetic history and the learner settings to train on it. */
  record Case(Scenario scenario, DecisionTreeLearner learner, long seed) {
    @Override
    public String toString() {
      return scenario.name();
    }
  }

  static Stream<Case> cases() {
    return Stream.of(
        new Case(new Scenario(
            "numeric inputs only",
            List.of(amount("amount", 0, 10_000), integer("score", 300, 850)),
            in -> number(in, "score") < 500 ? "REJECT" : number(in, "amount") >= 5000 ? "REVIEW" : "APPROVE",
            List.copyOf(VERDICTS), 0.05), new DecisionTreeLearner(6, 5), 1),
        new Case(new Scenario(
            "categorical inputs with quotes, backslashes and unicode",
            List.of(
                category("country", "DE", "US", "IN", "O\"Neil", "C:\\temp", "C:\\users", "Zürich ✓", "two\nlines", "tab\tx", "", "😀"),
                category("channel", "web", "branch", "app")),
            in -> switch ((String) in.get("country")) {
              case "DE", "Zürich ✓", "two\nlines", "😀" -> "APPROVE";
              case "O\"Neil", "C:\\users" -> "Escalate \"now\" \\ ✓";
              default -> "branch".equals(in.get("channel")) ? "REVIEW" : "REJECT";
            },
            List.copyOf(VERDICTS), 0.05), new DecisionTreeLearner(8, 2), 2),
        new Case(new Scenario(
            "boolean inputs and boolean outcome",
            List.of(flag("vip"), flag("firstOrder"), flag("flagged")),
            in -> !(Boolean) in.get("flagged") && ((Boolean) in.get("vip") || !(Boolean) in.get("firstOrder")),
            List.of(true, false), 0.1), new DecisionTreeLearner(5, 3), 3),
        new Case(new Scenario(
            "mixed inputs and numeric outcome",
            mixedFeatures(),
            in -> (Boolean) in.get("vip") ? 10_000
                : "IN".equals(in.get("country")) ? 2.5
                : number(in, "amount") < 3000 ? 1
                : number(in, "age") >= 65 ? -1 : 0.125,
            List.of(10_000, 2.5, 1, -1, 0.125), 0.05), new DecisionTreeLearner(8, 3), 4),
        new Case(new Scenario(
            "depth-limited tree with impure leaves",
            mixedFeatures(),
            in -> (Boolean) in.get("vip") ? "APPROVE" : number(in, "amount") < 3000 ? "REVIEW" : "REJECT",
            List.copyOf(VERDICTS), 0.25), new DecisionTreeLearner(2, 10), 5),
        new Case(new Scenario(
            "outcomes of mixed types",
            List.of(amount("amount", 0, 10_000), category("country", "DE", "US")),
            in -> number(in, "amount") < 2000 ? 100 : "DE".equals(in.get("country")) ? "MANUAL" : false,
            List.of(100, "MANUAL", false), 0.05), new DecisionTreeLearner(6, 3), 6),
        new Case(new Scenario(
            "unusual variable names & <XML> \"quotes\"",
            List.of(
                amount("order amount", 0, 1000),
                category("customer-tier", "gold", "silver", "bronze"),
                integer("größe", 1, 10),
                flag("is vip?"),
                category("null", "x", "y"),
                integer("and", 0, 9)),
            in -> (Boolean) in.get("is vip?") ? "APPROVE"
                : "gold".equals(in.get("customer-tier")) && number(in, "order amount") < 500 ? "APPROVE"
                : number(in, "größe") > 7 || number(in, "and") < 2 ? "REJECT"
                : "x".equals(in.get("null")) ? "REVIEW" : "REJECT",
            List.copyOf(VERDICTS), 0.02), new DecisionTreeLearner(10, 2), 7),
        new Case(new Scenario(
            "unanimous history without inputs",
            List.of(amount("amount", 0, 100), flag("vip")),
            in -> "APPROVE",
            List.of(), 0), new DecisionTreeLearner(5, 1), 8));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void brokerDecidesExactlyLikeTheTree(Case testCase) {
    Scenario scenario = testCase.scenario();
    List<Example> history = scenario.examples(HISTORY_SIZE, testCase.seed());
    DecisionTree learned = testCase.learner().fit(history, scenario.featureNames());
    Map<String, Object> first = history.getFirst().features();
    DecisionTree tree = testCase.seed() % 2 == 0 || first.isEmpty()
        ? learned : learned.whenMissing(Map.of(scenario.featureNames().getFirst(), first.get(scenario.featureNames().getFirst())));
    BrokerDmnEngine broker = BrokerDmnEngine.deploy(EXPORTER.export(DecisionRules.from(tree), DECISION_ID, scenario.name()));

    List<Map<String, Object>> inputs = new ArrayList<>(history.stream().map(Example::features).toList());
    Random random = new Random(testCase.seed());
    Map<String, List<Double>> thresholds = thresholds(tree);
    for (int i = 0; i < FUZZED_INPUTS; i++) {
      inputs.add(fuzz(scenario, thresholds, random));
    }

    int abstained = 0;
    for (Map<String, Object> variables : inputs) {
      Outcome expected = expected(tree, variables);
      Map<String, Object> output = broker.evaluate(DECISION_ID, variables);
      assertThat(output).as("no rule matched %s", variables).isNotNull();
      assertThat(Outcome.of(output)).as("decision for %s", variables).isEqualTo(expected);
      abstained += expected.decision() == null ? 1 : 0;
    }
    assertThat(abstained).as("decisions exercised").isLessThan(inputs.size());
    if (!tree.features().isEmpty()) {
      assertThat(abstained).as("abstentions exercised").isPositive();
    }
  }

  @Test
  void writesSchemaValidDmn13ThatQuotesUnusualNamesAndGuardsEveryInput() {
    Case unusual = cases().filter(c -> c.scenario().name().startsWith("unusual")).findFirst().orElseThrow();
    DecisionTree tree = unusual.learner().fit(unusual.scenario().examples(HISTORY_SIZE, unusual.seed()), unusual.scenario().featureNames());
    DecisionRules rules = DecisionRules.from(tree);

    DmnModelInstance model = Dmn.readModelFromStream(new ByteArrayInputStream(
        EXPORTER.export(rules, DECISION_ID, unusual.scenario().name()).getBytes(StandardCharsets.UTF_8)));
    Dmn.validateModel(model);
    Decision decision = model.getModelElementById(DECISION_ID);
    DecisionTable table = (DecisionTable) decision.getExpression();

    assertThat(model.getDefinitions().getDomElement().getNamespaceURI()).isEqualTo(DMN_13_NAMESPACE);
    assertThat(decision.getName()).isEqualTo(unusual.scenario().name());
    assertThat(table.getHitPolicy()).isEqualTo(HitPolicy.FIRST);
    assertThat(table.getInputs())
        .extracting(input -> input.getInputExpression().getText().getTextContent())
        .containsExactlyElementsOf(rules.inputs().stream().map(DecisionRules.Input::expression).toList())
        .contains("`order amount`", "`größe`", "`is vip?`", "`null`", "`and`");
    assertThat(table.getOutputs()).extracting(Output::getName)
        .containsExactly(DmnExporter.OUTPUT_DECISION, DmnExporter.OUTPUT_CONFIDENCE, DmnExporter.OUTPUT_RULE);
    assertThat(table.getRules()).hasSize(rules.inputs().size() + tree.leaves().size());
  }

  @ParameterizedTest
  @ValueSource(strings = {"\"null\\u0000byte\"", "\"bell\\u0007\""})
  void refusesStringsThatFeelCannotExpress(String literal) {
    DecisionTree asCategory = new DecisionTree(Map.of("code", FeatureType.STRING),
        new Node.Split("code", new Condition.EqualTo(literal), leaf("\"A\""), leaf("\"B\"")), 2);
    DecisionTree asOutcome = new DecisionTree(Map.of(), leaf(literal), 1);

    assertThatIllegalArgumentException().isThrownBy(() -> EXPORTER.export(DecisionRules.from(asCategory), DECISION_ID, "d"));
    assertThatIllegalArgumentException().isThrownBy(() -> EXPORTER.export(DecisionRules.from(asOutcome), DECISION_ID, "d"));
  }

  /** What the tree decides, in the form the DMN returns it: confidence to the exporter's 4 decimals. */
  private static Outcome expected(DecisionTree tree, Map<String, Object> variables) {
    return tree.predict(variables)
        .map(verdict -> new Outcome(verdict.label(), Outcome.rounded(verdict.confidence()), verdict.ruleId()))
        .orElseGet(() -> new Outcome(null, Outcome.rounded(0), "missing or unfamiliar input: " + firstUnusableInput(tree, variables)));
  }

  /** Guard rules come first, in input order, so the first unusable input names the abstention. */
  private static String firstUnusableInput(DecisionTree tree, Map<String, Object> variables) {
    return tree.features().entrySet().stream()
        .filter(feature -> {
          Object value = DecisionTree.filled(variables, tree.whenMissing()).get(feature.getKey());
          Range familiar = tree.familiar().get(feature.getKey());
          List<String> known = tree.known().get(feature.getKey());
          return !feature.getValue().accepts(value)
              || familiar != null && !familiar.contains(((Number) value).doubleValue())
              || known != null && !known.contains(Literal.of(value).orElseThrow());
        })
        .findFirst()
        .orElseThrow()
        .getKey();
  }

  /**
   * Random process variables: valid values, values exactly at and next to learned thresholds,
   * unseen categories, missing and null variables, mistyped values, and an unrelated variable.
   */
  private static Map<String, Object> fuzz(Scenario scenario, Map<String, List<Double>> thresholds, Random random) {
    Map<String, Object> variables = new HashMap<>();
    variables.put("unrelated", random.nextInt());
    for (Feature feature : scenario.features()) {
      int roll = random.nextInt(100);
      if (roll < 8) {
        continue;
      }
      variables.put(feature.name(), roll < 15 ? null
          : roll < 27 ? mistyped(feature.type(), random)
          : roll < 42 ? edgeValue(feature, thresholds.getOrDefault(feature.name(), List.of()), random)
          : feature.sampler().apply(random));
    }
    return variables;
  }

  private static Object edgeValue(Feature feature, List<Double> thresholds, Random random) {
    if (feature.type() == FeatureType.STRING) {
      return "never seen";
    }
    if (thresholds.isEmpty()) {
      return feature.sampler().apply(random);
    }
    double threshold = thresholds.get(random.nextInt(thresholds.size()));
    return switch (random.nextInt(5)) {
      case 0 -> threshold;
      case 1 -> Math.nextDown(threshold);
      case 2 -> Math.nextUp(threshold);
      case 3 -> (long) Math.floor(threshold);
      default -> (int) Math.ceil(threshold);
    };
  }

  private static Object mistyped(FeatureType type, Random random) {
    List<Object> wrong = switch (type) {
      case NUMBER -> List.of("42", "", true, List.of(1), Map.of("value", 1));
      case STRING -> List.of(42L, 4.2, false, List.of("DE"), Map.of("value", "DE"));
      case BOOLEAN -> List.of("true", 1L, 0.0, List.of(true));
    };
    return wrong.get(random.nextInt(wrong.size()));
  }

  private static Map<String, List<Double>> thresholds(DecisionTree tree) {
    Map<String, List<Double>> thresholds = new HashMap<>();
    collectThresholds(tree.root(), thresholds);
    return thresholds;
  }

  private static void collectThresholds(Node node, Map<String, List<Double>> thresholds) {
    if (node instanceof Node.Split split) {
      if (split.condition() instanceof Condition.LessThan less) {
        thresholds.computeIfAbsent(split.feature(), name -> new ArrayList<>()).add(less.threshold());
      }
      collectThresholds(split.match(), thresholds);
      collectThresholds(split.otherwise(), thresholds);
    }
  }

  private static List<Feature> mixedFeatures() {
    return List.of(amount("amount", 0, 10_000), category("country", "DE", "US", "IN"), flag("vip"), integer("age", 18, 90));
  }

  private static Node.Leaf leaf(String label) {
    return new Node.Leaf("R1", label, 1, 1);
  }

  /** A decision compared across tree and engine: decision as a literal (null when abstaining). */
  private record Outcome(String decision, BigDecimal confidence, String rule) {

    static Outcome of(Map<String, Object> output) {
      Object decision = output.get(DmnExporter.OUTPUT_DECISION);
      return new Outcome(
          decision == null ? null : Literal.of(decision).orElseThrow(),
          rounded(((Number) output.get(DmnExporter.OUTPUT_CONFIDENCE)).doubleValue()),
          (String) output.get(DmnExporter.OUTPUT_RULE));
    }

    static BigDecimal rounded(double confidence) {
      return BigDecimal.valueOf(confidence).setScale(4, RoundingMode.HALF_UP);
    }
  }

  @Test
  @SuppressWarnings("unchecked")
  void decidesSeveralVariablesAtOnce() {
    String approve = "{\"decision\":\"APPROVE\",\"note\":\"say \\\"hi\\\"\",\"days\":2.5}";
    DecisionTree tree = new DecisionTree(
        Map.of("amount", FeatureType.NUMBER),
        new DecisionTree.Node.Split("amount", new DecisionTree.Condition.LessThan(1000),
            new DecisionTree.Node.Leaf("R1", approve, 50, 0.95),
            new DecisionTree.Node.Leaf("R2", "{\"decision\":\"REJECT\",\"note\":null,\"days\":null}", 50, 0.95)), 100);
    BrokerDmnEngine engine = BrokerDmnEngine.deploy(EXPORTER.export(DecisionRules.from(tree), DECISION_ID, "several"));

    Map<String, Object> small = (Map<String, Object>) engine.evaluate(DECISION_ID, Map.of("amount", 10)).get("decision");
    Map<String, Object> large = (Map<String, Object>) engine.evaluate(DECISION_ID, Map.of("amount", 5000)).get("decision");

    assertThat(small).containsEntry("decision", "APPROVE").containsEntry("note", "say \"hi\"").containsEntry("days", 2.5);
    assertThat(large).containsEntry("decision", "REJECT").containsEntry("note", null).containsEntry("days", null);
  }
}
