package dev.understudy.demo;

/** Loyalty tier of the policy holder, with how common each tier is. */
enum CustomerTier {
  STANDARD("standard", 0.60),
  SILVER("silver", 0.25),
  GOLD("gold", 0.15);

  private final String variableValue;
  private final double share;

  CustomerTier(String variableValue, double share) {
    this.variableValue = variableValue;
    this.share = share;
  }

  /** The value stored in the {@code customerTier} process variable. */
  String variableValue() {
    return variableValue;
  }

  /** Fraction of all customers in this tier. */
  double share() {
    return share;
  }

  /** Reads a {@code customerTier} variable value back into the enum. */
  static CustomerTier fromVariableValue(String value) {
    for (CustomerTier tier : values()) {
      if (tier.variableValue.equals(value)) {
        return tier;
      }
    }
    throw new IllegalArgumentException("Unknown customer tier: " + value);
  }
}
