package dev.understudy.learning;

import java.util.Optional;

/** The kinds of input value a challenger can learn from. */
public enum FeatureType {
  NUMBER,
  STRING,
  BOOLEAN;

  public static Optional<FeatureType> of(Object value) {
    return switch (value) {
      case Number ignored -> Optional.of(NUMBER);
      case String ignored -> Optional.of(STRING);
      case Boolean ignored -> Optional.of(BOOLEAN);
      case null, default -> Optional.empty();
    };
  }

  public boolean accepts(Object value) {
    return of(value).filter(this::equals).isPresent();
  }
}
