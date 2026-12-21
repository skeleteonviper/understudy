package dev.understudy.learning;

/** Inclusive bounds of a numeric input; null means unbounded on that side. */
public record Range(Double min, Double max) {

  public Range {
    if (min != null && max != null && min > max) {
      throw new IllegalArgumentException("Range minimum %s is above its maximum %s".formatted(min, max));
    }
  }

  public boolean contains(double value) {
    return (min == null || value >= min) && (max == null || value <= max);
  }

  /** Whether the other range allows every value this one does. */
  public boolean isWithin(Range other) {
    return (other.min == null || min != null && min >= other.min) && (other.max == null || max != null && max <= other.max);
  }

  /** The values both ranges allow. */
  public Range and(Range other) {
    return new Range(
        min == null ? other.min : other.min == null ? min : Math.max(min, other.min),
        max == null ? other.max : other.max == null ? max : Math.min(max, other.max));
  }
}
