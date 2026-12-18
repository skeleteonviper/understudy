package dev.understudy.learning;

import dev.understudy.domain.Literal;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Function;

/**
 * Reproducible decision histories for tests: inputs sampled at random (fixed seed) and labelled
 * by a known policy, optionally with label noise so that leaves are not all perfectly confident.
 */
public final class SyntheticData {

  private SyntheticData() {}

  /** One input variable and how to sample a valid value for it. */
  public record Feature(String name, FeatureType type, Function<Random, Object> sampler) {}

  /**
   * @param policy the "human" decision for a set of inputs (a String, Number or Boolean)
   * @param noiseOutcomes outcomes a noisy decision is drawn from
   * @param noise probability that a decision ignores the policy
   */
  public record Scenario(
      String name,
      List<Feature> features,
      Function<Map<String, Object>, Object> policy,
      List<Object> noiseOutcomes,
      double noise) {

    public List<String> featureNames() {
      return features.stream().map(Feature::name).toList();
    }

    /** Valid inputs for every feature. */
    public Map<String, Object> sample(Random random) {
      Map<String, Object> inputs = new LinkedHashMap<>();
      features.forEach(feature -> inputs.put(feature.name(), feature.sampler().apply(random)));
      return inputs;
    }

    public String decide(Map<String, Object> inputs, Random random) {
      Object outcome = random.nextDouble() < noise
          ? noiseOutcomes.get(random.nextInt(noiseOutcomes.size()))
          : policy.apply(inputs);
      return Literal.of(outcome).orElseThrow();
    }

    public List<Example> examples(int size, long seed) {
      Random random = new Random(seed);
      List<Example> examples = new ArrayList<>(size);
      for (int i = 0; i < size; i++) {
        Map<String, Object> inputs = sample(random);
        examples.add(new Example(inputs, decide(inputs, random)));
      }
      return examples;
    }

    @Override
    public String toString() {
      return name;
    }
  }

  /** Integers in [min, max], alternately boxed as Integer and Long like real process variables. */
  public static Feature integer(String name, int min, int max) {
    return new Feature(name, FeatureType.NUMBER, random -> {
      int value = min + random.nextInt(max - min + 1);
      return random.nextBoolean() ? (Object) value : (Object) (long) value;
    });
  }

  /** Amounts with two decimals in [min, max). */
  public static Feature amount(String name, double min, double max) {
    return new Feature(name, FeatureType.NUMBER, random -> BigDecimal.valueOf(min + random.nextDouble() * (max - min))
        .setScale(2, RoundingMode.HALF_UP)
        .doubleValue());
  }

  public static Feature category(String name, String... values) {
    return new Feature(name, FeatureType.STRING, random -> values[random.nextInt(values.length)]);
  }

  public static Feature flag(String name) {
    return new Feature(name, FeatureType.BOOLEAN, Random::nextBoolean);
  }

  public static double number(Map<String, Object> inputs, String name) {
    return ((Number) inputs.get(name)).doubleValue();
  }
}
