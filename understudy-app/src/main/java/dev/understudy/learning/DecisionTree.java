package dev.understudy.learning;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import dev.understudy.domain.Literal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * A learned challenger: a binary decision tree whose every leaf becomes one readable rule. It is
 * immutable and serialised to JSON for storage.
 *
 * @param features the inputs the tree actually uses, in policy order, with their types
 * @param root the first decision point
 * @param trainedOn number of past decisions it was learned from
 * @param familiar the values of each numeric input it may judge: the range seen in past decisions, narrowed by the
 *     policy's limits. Trees stored before ranges existed have none
 * @param known the categories of each text input seen in past decisions, as {@link Literal}s; a new one is unfamiliar
 */
public record DecisionTree(
    Map<String, FeatureType> features,
    Node root,
    int trainedOn,
    Map<String, Range> familiar,
    Map<String, List<String>> known) {

  public DecisionTree {
    features = Collections.unmodifiableMap(new LinkedHashMap<>(features));
    familiar = familiar == null ? Map.of() : Map.copyOf(familiar);
    known = known == null ? Map.of() : Map.copyOf(known);
  }

  /** A tree that judges any value of the right type. */
  public DecisionTree(Map<String, FeatureType> features, Node root, int trainedOn) {
    this(features, root, trainedOn, Map.of(), Map.of());
  }

  /**
   * Predicts what a person would decide. Abstains (empty) when any input the tree relies on is
   * missing, has an unexpected type or is unfamiliar: in that case a person must decide.
   */
  public Optional<Verdict> predict(Map<String, ?> inputs) {
    boolean complete = features.entrySet().stream()
        .allMatch(feature -> feature.getValue().accepts(inputs.get(feature.getKey()))
            && isFamiliar(feature.getKey(), inputs.get(feature.getKey())));
    if (!complete) {
      return Optional.empty();
    }
    Node node = root;
    while (node instanceof Node.Split split) {
      node = split.condition().test(inputs.get(split.feature())) ? split.match() : split.otherwise();
    }
    Node.Leaf leaf = (Node.Leaf) node;
    return Optional.of(new Verdict(leaf.label(), leaf.confidence(), leaf.ruleId()));
  }

  private boolean isFamiliar(String feature, Object value) {
    Range range = familiar.get(feature);
    if (range != null && !(value instanceof Number number && range.contains(number.doubleValue()))) {
      return false;
    }
    List<String> categories = known.get(feature);
    return categories == null || Literal.of(value).filter(categories::contains).isPresent();
  }

  /** The leaves in rule order (R1, R2, ...). */
  public List<Node.Leaf> leaves() {
    List<Node.Leaf> leaves = new ArrayList<>();
    collect(root, leaves);
    return leaves;
  }

  private static void collect(Node node, List<Node.Leaf> leaves) {
    switch (node) {
      case Node.Leaf leaf -> leaves.add(leaf);
      case Node.Split split -> {
        collect(split.match(), leaves);
        collect(split.otherwise(), leaves);
      }
    }
  }

  /** What the challenger would decide, how sure it is, and which rule produced it. */
  public record Verdict(String label, double confidence, String ruleId) {}

  @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "node")
  @JsonSubTypes({
      @JsonSubTypes.Type(value = Node.Leaf.class, name = "leaf"),
      @JsonSubTypes.Type(value = Node.Split.class, name = "split")
  })
  public sealed interface Node {

    /**
     * @param support how many past decisions reached this leaf
     * @param confidence Laplace-smoothed share of those that match {@code label}
     */
    record Leaf(String ruleId, String label, int support, double confidence) implements Node {}

    record Split(String feature, Condition condition, Node match, Node otherwise) implements Node {}
  }

  @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "test")
  @JsonSubTypes({
      @JsonSubTypes.Type(value = Condition.LessThan.class, name = "lessThan"),
      @JsonSubTypes.Type(value = Condition.EqualTo.class, name = "equalTo")
  })
  public sealed interface Condition {

    boolean test(Object value);

    /** Numeric split: {@code value < threshold}. */
    record LessThan(double threshold) implements Condition {
      @Override
      public boolean test(Object value) {
        return value instanceof Number number && number.doubleValue() < threshold;
      }
    }

    /** Categorical split: {@code value == literal}, for strings and booleans. */
    record EqualTo(String literal) implements Condition {
      @Override
      public boolean test(Object value) {
        return Literal.of(value).filter(literal::equals).isPresent();
      }
    }
  }
}
