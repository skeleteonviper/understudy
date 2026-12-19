package dev.understudy.challenger;

/**
 * Turns a measured agreement into one that can be relied on. 19 of 20 and 1900 of 2000 are both 95%,
 * but the first may well be luck. The proven agreement is the exact (Clopper-Pearson) lower bound:
 * if the true agreement were any lower, a result this good would occur less than 5% of the time.
 */
final class ProvenAgreement {

  private static final double CHANCE_OF_LUCK = 0.05;
  private static final int BISECTIONS = 50;

  private ProvenAgreement() {}

  static double of(long agreed, long decisions) {
    if (agreed == 0) {
      return 0;
    }
    double low = 0;
    double high = 1;
    for (int i = 0; i < BISECTIONS; i++) {
      double middle = (low + high) / 2;
      if (chanceOfAtLeast(agreed, decisions, middle) < CHANCE_OF_LUCK) {
        low = middle;
      } else {
        high = middle;
      }
    }
    return low;
  }

  /** The binomial probability of {@code agreed} or more agreements, summed in log space to avoid underflow. */
  private static double chanceOfAtLeast(long agreed, long decisions, double agreement) {
    double logAgree = Math.log(agreement);
    double logDisagree = Math.log1p(-agreement);
    double logTerm = decisions * logAgree;
    double sum = Math.exp(logTerm);
    for (long k = decisions - 1; k >= agreed; k--) {
      logTerm += Math.log((double) (k + 1) / (decisions - k)) + logDisagree - logAgree;
      sum += Math.exp(logTerm);
    }
    return sum;
  }
}
