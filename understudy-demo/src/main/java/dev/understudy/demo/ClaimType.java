package dev.understudy.demo;

/**
 * Kind of insurance claim, with how common it is and how large it usually is.
 *
 * <p>The amount parameters describe a log-normal distribution: most claims cluster around the
 * median, while a few are much larger. That long tail is what makes the "investigate large
 * claims" rule visible in the data.
 */
enum ClaimType {
  GLASS("glass", 0.25, 600, 0.6),
  MOTOR("motor", 0.40, 3_000, 0.8),
  HOME("home", 0.25, 4_000, 0.9),
  TRAVEL("travel", 0.10, 900, 0.8);

  private final String variableValue;
  private final double share;
  private final double medianAmount;
  private final double amountSpread;

  ClaimType(String variableValue, double share, double medianAmount, double amountSpread) {
    this.variableValue = variableValue;
    this.share = share;
    this.medianAmount = medianAmount;
    this.amountSpread = amountSpread;
  }

  /** The value stored in the {@code claimType} process variable. */
  String variableValue() {
    return variableValue;
  }

  /** Fraction of all claims that are of this type. */
  double share() {
    return share;
  }

  /** Median claim amount for this type. */
  double medianAmount() {
    return medianAmount;
  }

  /** Standard deviation of the natural log of the amount (higher means a longer tail). */
  double amountSpread() {
    return amountSpread;
  }

  /** Reads a {@code claimType} variable value back into the enum. */
  static ClaimType fromVariableValue(String value) {
    for (ClaimType type : values()) {
      if (type.variableValue.equals(value)) {
        return type;
      }
    }
    throw new IllegalArgumentException("Unknown claim type: " + value);
  }
}
