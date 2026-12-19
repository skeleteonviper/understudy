package dev.understudy.challenger;

/**
 * How a challenger's predictions compared with what people actually decided.
 *
 * @param scored predictions whose task a person has decided
 * @param abstained of those, predictions where the challenger declined to decide
 * @param agreed non-abstained predictions that matched the person
 * @param confident predictions at or above the minimum confidence: the ones graduation automates
 * @param confidentAgreed confident predictions that matched the person
 */
public record AgreementStats(long scored, long abstained, long agreed, long confident, long confidentAgreed) {

  public static final AgreementStats NONE = new AgreementStats(0, 0, 0, 0, 0);

  /** Agreement over all predictions the challenger made. */
  public double agreement() {
    return ratio(agreed, scored - abstained);
  }

  /** Agreement on the cases that would be automated: the number graduation depends on. */
  public double confidentAgreement() {
    return ratio(confidentAgreed, confident);
  }

  /** The confident agreement that is proven, not just measured: see {@link ProvenAgreement}. */
  public double provenAgreement() {
    return ProvenAgreement.of(confidentAgreed, confident);
  }

  /** Share of decided tasks the challenger was confident about: the achievable automation rate. */
  public double coverage() {
    return ratio(confident, scored);
  }

  private static double ratio(long part, long whole) {
    return whole == 0 ? 0 : (double) part / whole;
  }
}
