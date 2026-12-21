package dev.understudy.dmn;

import dev.understudy.domain.Literal;
import dev.understudy.learning.DecisionTree;
import dev.understudy.learning.DecisionTree.Condition;
import dev.understudy.learning.DecisionTree.Node;
import dev.understudy.learning.FeatureType;
import dev.understudy.learning.Range;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A learned tree flattened into decision-table rules written in FEEL. It is the single source for
 * everything that shows rules to people or the engine: the DMN file and the graduation report.
 *
 * @param inputs the table's input columns
 * @param outputType FEEL type of the decision, or null when past decisions had mixed types or several variables
 * @param rules one rule per tree leaf, mutually exclusive, in leaf order
 */
public record DecisionRules(List<Input> inputs, String outputType, List<Rule> rules) {

  /** Any value; used where a rule does not constrain an input. */
  public static final String ANY = "-";

  private static final Pattern FEEL_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

  /**
   * FEEL keywords. Unquoted, a variable named like one is read as a literal ({@code null},
   * {@code true}) or is a syntax error ({@code and}, {@code in}), so these names are quoted too.
   */
  private static final Set<String> FEEL_KEYWORDS = Set.of(
      "null", "true", "false", "function", "if", "then", "else", "for", "return", "in", "some", "every",
      "satisfies", "and", "or", "between", "instance", "of", "not");

  /**
   * @param name the process variable
   * @param feelType FEEL type of the column
   */
  public record Input(String name, String feelType, Range familiar, List<String> known, String whenMissing) {

    /**
     * The variable, or the value a missing one counts as, as a FEEL expression; unusual names and keywords are quoted
     * with backticks.
     */
    public String expression() {
      String variable = FEEL_NAME.matcher(name).matches() && !FEEL_KEYWORDS.contains(name) ? name : "`" + name + "`";
      return whenMissing == null ? variable : "if " + variable + " = null then " + whenMissing + " else " + variable;
    }

    /** Matches a missing or unfamiliar value or one of the wrong type: the challenger then abstains. */
    public String missingTest() {
      StringBuilder test = new StringBuilder("not(? instance of ").append(feelType);
      if (familiar != null && familiar.min() != null) {
        test.append(" and ? >= ").append(number(familiar.min()));
      }
      if (familiar != null && familiar.max() != null) {
        test.append(" and ? <= ").append(number(familiar.max()));
      }
      if (known != null) {
        test.append(" and list contains([").append(String.join(", ", known)).append("], ?)");
      }
      return test.append(")").toString();
    }
  }

  /**
   * @param tests one FEEL unary test per input, in input order ({@link #ANY} for no constraint)
   * @param outcome the decision as a FEEL literal; a context when it has several variables
   */
  public record Rule(String id, List<String> tests, String outcome, double confidence, int support) {}

  public static DecisionRules from(DecisionTree tree) {
    List<Input> inputs = tree.features().entrySet().stream()
        .map(feature -> new Input(feature.getKey(), feelType(feature.getValue()),
            tree.familiar().get(feature.getKey()), tree.known().get(feature.getKey()),
            Literal.of(tree.whenMissing().get(feature.getKey())).orElse(null)))
        .toList();
    List<Rule> rules = new ArrayList<>();
    collect(tree.root(), new HashMap<>(), inputs, rules);
    Set<String> types = new LinkedHashSet<>();
    rules.forEach(rule -> types.add(Literal.feelType(rule.outcome())));
    return new DecisionRules(inputs, types.size() == 1 ? types.iterator().next() : null, List.copyOf(rules));
  }

  private static void collect(Node node, Map<String, Constraint> path, List<Input> inputs, List<Rule> rules) {
    switch (node) {
      case Node.Leaf leaf -> {
        List<String> tests = inputs.stream()
            .map(input -> path.getOrDefault(input.name(), Constraint.NONE).feel())
            .toList();
        rules.add(new Rule(leaf.ruleId(), tests, leaf.label(), leaf.confidence(), leaf.support()));
      }
      case Node.Split split -> {
        Constraint current = path.getOrDefault(split.feature(), Constraint.NONE);
        collect(split.match(), with(path, split.feature(), current.and(split.condition(), true)), inputs, rules);
        collect(split.otherwise(), with(path, split.feature(), current.and(split.condition(), false)), inputs, rules);
      }
    }
  }

  private static Map<String, Constraint> with(Map<String, Constraint> path, String feature, Constraint constraint) {
    Map<String, Constraint> next = new HashMap<>(path);
    next.put(feature, constraint);
    return next;
  }

  private static String number(double value) {
    return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
  }

  private static String feelType(FeatureType type) {
    return switch (type) {
      case NUMBER -> "number";
      case STRING -> "string";
      case BOOLEAN -> "boolean";
    };
  }

  /**
   * Everything a path through the tree says about one input: a numeric range [lower, upper), or a
   * categorical "equals" / "none of" constraint.
   */
  private record Constraint(Double lower, Double upper, String equalTo, Set<String> noneOf) {

    static final Constraint NONE = new Constraint(null, null, null, Set.of());

    Constraint and(Condition condition, boolean holds) {
      return switch (condition) {
        case Condition.LessThan less when holds ->
            new Constraint(lower, upper == null ? less.threshold() : Math.min(upper, less.threshold()), equalTo, noneOf);
        case Condition.LessThan less ->
            new Constraint(lower == null ? less.threshold() : Math.max(lower, less.threshold()), upper, equalTo, noneOf);
        case Condition.EqualTo equal when holds -> new Constraint(lower, upper, equal.literal(), noneOf);
        case Condition.EqualTo equal -> {
          Set<String> excluded = new LinkedHashSet<>(noneOf);
          excluded.add(equal.literal());
          yield new Constraint(lower, upper, equalTo, excluded);
        }
      };
    }

    String feel() {
      if (equalTo != null) {
        return equalTo;
      }
      if (!noneOf.isEmpty()) {
        return "not(" + String.join(", ", noneOf) + ")";
      }
      if (lower != null && upper != null) {
        return "[" + number(lower) + ".." + number(upper) + "[";
      }
      if (upper != null) {
        return "< " + number(upper);
      }
      return lower != null ? ">= " + number(lower) : ANY;
    }
  }
}
