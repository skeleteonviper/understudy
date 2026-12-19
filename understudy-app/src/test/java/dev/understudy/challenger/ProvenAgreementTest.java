package dev.understudy.challenger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ProvenAgreementTest {

  /** With no disagreement the bound is 0.05^(1/n): 59 decisions prove 95%, 299 prove 99%. */
  @ParameterizedTest
  @CsvSource({"0, 0, 0", "0, 20, 0", "10, 10, 0.7411", "59, 59, 0.9505", "299, 299, 0.9900", "19, 20, 0.7839"})
  void matchesKnownClopperPearsonBounds(long agreed, long decisions, double proven) {
    assertThat(ProvenAgreement.of(agreed, decisions)).isCloseTo(proven, within(0.0001));
  }

  @Test
  void theSameMeasuredAgreementProvesMoreWithMoreDecisions() {
    assertThat(ProvenAgreement.of(1_900, 2_000)).isBetween(0.94, 0.95);
    assertThat(ProvenAgreement.of(99_000, 100_000)).as("no underflow").isBetween(0.989, 0.99);
  }
}
