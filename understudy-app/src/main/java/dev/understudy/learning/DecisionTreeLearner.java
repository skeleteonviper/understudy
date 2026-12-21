package dev.understudy.learning;

import dev.understudy.domain.Literal;
import dev.understudy.learning.DecisionTree.Condition;
import dev.understudy.learning.DecisionTree.Node;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.DoubleSummaryStatistics;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Learns a {@link DecisionTree} from past decisions with CART (Gini impurity, binary splits).
 *
 * <p>A tree was chosen over opaque models on purpose: each leaf is a rule a business reviewer can
 * read, and the whole tree converts one-to-one into a DMN decision table the engine can run.
 * Instances are immutable and thread-safe.
 */
public final class DecisionTreeLearner {

  private static final double MIN_GAIN = 1e-12;

  /** Standard normal quantiles: how unlikely a split must be under pure chance. */
  private static final double ONE_IN_1_000 = 3.09;

  /** For numbers, where the best of possibly hundreds of thresholds was picked. */
  private static final double ONE_IN_100_000 = 4.26;

  /** Every distinct decision is a column of every count; a task with more is not a decision people make. */
  static final int MAX_LABELS = 200;

  /**
   * An input whose distinct texts are longer in total is a name, a number written as text or a free text, not a
   * category: rules on single values of it say nothing, and the tree would have to list them all.
   */
  static final int MAX_CATEGORY_CHARACTERS = 100_000;

  private final int maxDepth;
  private final int minSamplesLeaf;

  public DecisionTreeLearner(int maxDepth, int minSamplesLeaf) {
    if (maxDepth < 1 || minSamplesLeaf < 1) {
      throw new IllegalArgumentException("maxDepth and minSamplesLeaf must be at least 1");
    }
    this.maxDepth = maxDepth;
    this.minSamplesLeaf = minSamplesLeaf;
  }

  /**
   * @param examples past decisions; those missing any usable input are left out, mirroring the
   *     tree's rule of abstaining when an input is missing
   * @param candidateFeatures input names to consider, in policy order
   * @throws IllegalArgumentException when no example is usable, or there are more than {@value #MAX_LABELS} decisions
   */
  public DecisionTree fit(List<Example> examples, List<String> candidateFeatures) {
    return fit(examples, candidateFeatures, Map.of());
  }

  /**
   * Learns like {@link #fit(List, List)} and keeps the tree to familiar ground: it abstains outside the numeric
   * ranges and the categories seen in the examples, and outside the given limits.
   *
   * @param limits bounds for numeric features; a limited feature is always checked, even if no rule uses it
   * @throws IllegalArgumentException also when a limited feature is not a number in the past decisions
   */
  public DecisionTree fit(List<Example> examples, List<String> candidateFeatures, Map<String, Range> limits) {
    Map<String, FeatureType> types = inferTypes(examples, candidateFeatures);
    List<Example> usable = examples.stream()
        .filter(example -> types.entrySet().stream()
            .allMatch(type -> type.getValue().accepts(example.features().get(type.getKey()))))
        .toList();
    if (usable.isEmpty()) {
      throw new IllegalArgumentException("No past decision has a complete, consistently typed set of inputs");
    }
    Builder builder = new Builder(usable, types);
    Node root = builder.build(allIndexes(usable.size()), 0);
    Map<String, FeatureType> used = new LinkedHashMap<>();
    types.forEach((name, type) -> {
      if (builder.usedFeatures.contains(name) || limits.containsKey(name)) {
        used.put(name, type);
      }
    });
    for (String limited : limits.keySet()) {
      if (used.get(limited) != FeatureType.NUMBER) {
        throw new IllegalArgumentException("'%s' has a limit but is not a numeric input".formatted(limited));
      }
    }
    Map<String, Range> familiar = new LinkedHashMap<>();
    used.forEach((name, type) -> {
      if (type == FeatureType.NUMBER) {
        Range seen = seenRange(usable, name);
        familiar.put(name, limits.containsKey(name) ? seen.and(limits.get(name)) : seen);
      }
    });
    Map<String, List<String>> known = new LinkedHashMap<>();
    used.forEach((name, type) -> {
      if (type == FeatureType.STRING) {
        known.put(name, usable.stream()
            .flatMap(example -> Literal.of(example.features().get(name)).stream())
            .distinct().sorted().toList());
      }
    });
    return new DecisionTree(used, root, usable.size(), familiar, known, Map.of());
  }

  private static Range seenRange(List<Example> examples, String feature) {
    DoubleSummaryStatistics seen = examples.stream()
        .mapToDouble(example -> ((Number) example.features().get(feature)).doubleValue())
        .summaryStatistics();
    return new Range(seen.getMin(), seen.getMax());
  }

  /** A feature is learnable only if every non-null value it takes has one and the same type. */
  private static Map<String, FeatureType> inferTypes(List<Example> examples, List<String> candidates) {
    Map<String, FeatureType> types = new LinkedHashMap<>();
    for (String name : candidates) {
      Set<Optional<FeatureType>> seen = new LinkedHashSet<>();
      examples.stream()
          .map(example -> example.features().get(name))
          .filter(value -> value != null)
          .forEach(value -> seen.add(FeatureType.of(value)));
      if (seen.size() == 1 && seen.iterator().next().isPresent() && !hasTooManyCategories(examples, name)) {
        types.put(name, seen.iterator().next().get());
      }
    }
    return types;
  }

  private static boolean hasTooManyCategories(List<Example> examples, String feature) {
    Set<String> texts = new HashSet<>();
    int characters = 0;
    for (Example example : examples) {
      if (example.features().get(feature) instanceof String text && texts.add(text)) {
        characters += text.length() + 1;
        if (characters > MAX_CATEGORY_CHARACTERS) {
          return true;
        }
      }
    }
    return false;
  }

  private static List<Integer> allIndexes(int size) {
    List<Integer> indexes = new ArrayList<>(size);
    for (int i = 0; i < size; i++) {
      indexes.add(i);
    }
    return indexes;
  }

  /** Per-fit state, so the learner itself stays stateless. */
  private final class Builder {

    private final List<Example> examples;
    private final Map<String, FeatureType> types;
    private final List<String> labels;
    private final int[] labelOfRow;
    private final Set<String> usedFeatures = new LinkedHashSet<>();
    private int nextRule = 1;

    Builder(List<Example> examples, Map<String, FeatureType> types) {
      this.examples = examples;
      this.types = types;
      this.labels = List.copyOf(new TreeSet<>(examples.stream().map(Example::label).toList()));
      if (labels.size() > MAX_LABELS) {
        throw new IllegalArgumentException("There are %d different decisions; at most %d can be learned".formatted(labels.size(), MAX_LABELS));
      }
      this.labelOfRow = examples.stream().mapToInt(example -> Collections.binarySearch(labels, example.label())).toArray();
    }

    Node build(List<Integer> rows, int depth) {
      int[] counts = counts(rows);
      if (depth >= maxDepth || rows.size() < 2 * minSamplesLeaf || isPure(counts)) {
        return leaf(counts, rows.size());
      }
      Optional<Candidate> best = bestSplit(rows, gini(counts, rows.size()));
      if (best.isEmpty()) {
        return leaf(counts, rows.size());
      }
      Candidate split = best.get();
      usedFeatures.add(split.feature());
      List<Integer> match = new ArrayList<>();
      List<Integer> otherwise = new ArrayList<>();
      for (int row : rows) {
        Object value = examples.get(row).features().get(split.feature());
        (split.condition().test(value) ? match : otherwise).add(row);
      }
      // Built depth-first, match branch first, so rule ids follow the order DMN rules are listed in.
      Node matchNode = build(match, depth + 1);
      Node otherwiseNode = build(otherwise, depth + 1);
      return new Node.Split(split.feature(), split.condition(), matchNode, otherwiseNode);
    }

    private Optional<Candidate> bestSplit(List<Integer> rows, double parentImpurity) {
      Candidate best = null;
      for (Map.Entry<String, FeatureType> feature : types.entrySet()) {
        Optional<Candidate> candidate = feature.getValue() == FeatureType.NUMBER
            ? bestNumericSplit(rows, feature.getKey())
            : bestCategoricalSplit(rows, feature.getKey());
        if (candidate.isPresent() && (best == null || candidate.get().impurity() < best.impurity() - MIN_GAIN)) {
          best = candidate.get();
        }
      }
      int present = (int) Arrays.stream(counts(rows)).filter(count -> count > 0).count();
      return Optional.ofNullable(best)
          .filter(candidate -> isSignificant(parentImpurity, candidate, rows.size(), present));
    }

    /** Sorted sweep over the values: O(n log n) per feature. */
    private Optional<Candidate> bestNumericSplit(List<Integer> rows, String feature) {
      List<Integer> sorted = new ArrayList<>(rows);
      sorted.sort(Comparator.comparingDouble(row -> number(row, feature)));
      int[] left = new int[labels.size()];
      int[] right = counts(rows);
      Candidate best = null;
      for (int i = 0; i < sorted.size() - 1; i++) {
        int label = labelIndex(sorted.get(i));
        left[label]++;
        right[label]--;
        double current = number(sorted.get(i), feature);
        double next = number(sorted.get(i + 1), feature);
        int leftSize = i + 1;
        int rightSize = sorted.size() - leftSize;
        if (current == next || leftSize < minSamplesLeaf || rightSize < minSamplesLeaf) {
          continue;
        }
        double impurity = weighted(left, leftSize, right, rightSize);
        if (best == null || impurity < best.impurity() - MIN_GAIN) {
          best = new Candidate(feature, new Condition.LessThan((current + next) / 2), impurity);
        }
      }
      return Optional.ofNullable(best);
    }

    /** One-versus-rest split for each distinct value, in sorted order; one pass counts them all. */
    private Optional<Candidate> bestCategoricalSplit(List<Integer> rows, String feature) {
      Map<String, int[]> matches = new TreeMap<>();
      rows.forEach(row -> matches.computeIfAbsent(literal(row, feature), value -> new int[labels.size()])[labelIndex(row)]++);
      int[] all = counts(rows);
      Candidate best = null;
      for (Map.Entry<String, int[]> value : matches.entrySet()) {
        int[] match = value.getValue();
        int matchSize = Arrays.stream(match).sum();
        int otherSize = rows.size() - matchSize;
        if (matchSize < minSamplesLeaf || otherSize < minSamplesLeaf) {
          continue;
        }
        int[] other = new int[labels.size()];
        for (int label = 0; label < other.length; label++) {
          other[label] = all[label] - match[label];
        }
        double impurity = weighted(match, matchSize, other, otherSize);
        if (best == null || impurity < best.impurity() - MIN_GAIN) {
          best = new Candidate(feature, new Condition.EqualTo(value.getKey()), impurity);
        }
      }
      return Optional.ofNullable(best);
    }

    /** Majority label; ties go to the first label in sorted order, so training is deterministic. */
    private Node.Leaf leaf(int[] counts, int size) {
      int best = 0;
      for (int label = 1; label < counts.length; label++) {
        if (counts[label] > counts[best]) {
          best = label;
        }
      }
      double confidence = (counts[best] + 1.0) / (size + labels.size());
      return new Node.Leaf("R" + nextRule++, labels.get(best), size, confidence);
    }

    private int[] counts(List<Integer> rows) {
      int[] counts = new int[labels.size()];
      rows.forEach(row -> counts[labelIndex(row)]++);
      return counts;
    }

    private int labelIndex(int row) {
      return labelOfRow[row];
    }

    private double number(int row, String feature) {
      return ((Number) examples.get(row).features().get(feature)).doubleValue();
    }

    private String literal(int row, String feature) {
      return Literal.of(examples.get(row).features().get(feature)).orElseThrow();
    }
  }

  private static boolean isPure(int[] counts) {
    return Arrays.stream(counts).filter(count -> count > 0).count() <= 1;
  }

  /**
   * Whether chance is ruled out as the explanation of a split, so people's occasional mistakes do
   * not turn into rules. Light and Margolin's analysis of variance for categories: the explained share of the Gini
   * impurity, scaled by the sample size, follows a chi-squared distribution when the input is irrelevant.
   */
  private static boolean isSignificant(double before, Candidate split, int size, int labels) {
    int freedom = labels - 1;
    double statistic = (size - 1.0) * freedom * (before - split.impurity()) / before;
    double spread = 2.0 / (9 * freedom); // Wilson and Hilferty's approximation of the critical value
    double quantile = split.condition() instanceof Condition.LessThan ? ONE_IN_100_000 : ONE_IN_1_000;
    return statistic > freedom * Math.pow(1 - spread + quantile * Math.sqrt(spread), 3);
  }

  private static double weighted(int[] left, int leftSize, int[] right, int rightSize) {
    int total = leftSize + rightSize;
    return (leftSize * gini(left, leftSize) + rightSize * gini(right, rightSize)) / total;
  }

  private static double gini(int[] counts, int size) {
    double sum = 0;
    for (int count : counts) {
      double share = (double) count / size;
      sum += share * share;
    }
    return 1 - sum;
  }

  private record Candidate(String feature, Condition condition, double impurity) {}
}
