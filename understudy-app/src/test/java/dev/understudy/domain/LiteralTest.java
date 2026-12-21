package dev.understudy.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

class LiteralTest {

  static Stream<Arguments> scalars() {
    return Stream.of(
        Arguments.of("APPROVE", "\"APPROVE\""),
        Arguments.of("", "\"\""),
        Arguments.of("say \"hi\"", "\"say \\\"hi\\\"\""),
        Arguments.of("C:\\temp", "\"C:\\\\temp\""),
        Arguments.of("two\nlines", "\"two\\nlines\""),
        Arguments.of("Zürich ✓", "\"Zürich ✓\""),
        Arguments.of(true, "true"),
        Arguments.of(false, "false"),
        Arguments.of(2, "2"),
        Arguments.of(2L, "2"),
        Arguments.of(2.0, "2"),
        Arguments.of(2.0f, "2"),
        Arguments.of(new BigDecimal("2.50"), "2.5"),
        Arguments.of(2.5, "2.5"),
        Arguments.of(-0.0, "0"),
        Arguments.of(0.1, "0.1"),
        Arguments.of(1e20, "100000000000000000000"),
        Arguments.of(new BigDecimal("1E-7"), "0.0000001"),
        Arguments.of(new BigInteger("12345678901234567890"), "12345678901234567890"));
  }

  @ParameterizedTest(name = "{0} -> {1}")
  @MethodSource("scalars")
  void scalarValuesHaveCanonicalJsonLiterals(Object value, String literal) {
    assertThat(Literal.of(value)).contains(literal);
  }

  static Stream<Object> nonScalars() {
    return Stream.of(null, List.of("a"), Map.of("a", 1), new Object(), 'c');
  }

  @ParameterizedTest
  @MethodSource("nonScalars")
  void nonScalarValuesHaveNoLiteral(Object value) {
    assertThat(Literal.of(value)).isEmpty();
  }

  @ParameterizedTest(name = "{0} is a {1}")
  @CsvSource(delimiter = '|', value = {
      "\"APPROVE\"|string",
      "\"true\"|string",
      "\"\"|string",
      "true|boolean",
      "false|boolean",
      "2|number",
      "-2.5|number"
  })
  void feelTypeOfLiteral(String literal, String feelType) {
    assertThat(Literal.feelType(literal)).isEqualTo(feelType);
  }

  @Test
  void aDecisionOfSeveralVariablesIsOneLiteralWhateverTheirOrder() {
    Map<String, Object> decided = Map.of("tier", "B", "decision", "APPROVE", "days", 2.0);

    assertThat(Literal.of(List.of("decision", "tier", "days"), decided))
        .contains("{\"days\":2,\"decision\":\"APPROVE\",\"tier\":\"B\"}")
        .isEqualTo(Literal.of(List.of("tier", "days", "decision"), decided));
    assertThat(Literal.of(List.of("decision"), decided)).contains("\"APPROVE\"");
  }

  @Test
  void onlyTheMainVariableMustBeSet() {
    assertThat(Literal.of(List.of("decision", "tier"), Map.of("decision", "REJECT")))
        .contains("{\"decision\":\"REJECT\",\"tier\":null}");
    assertThat(Literal.of(List.of("decision", "tier"), Map.of("tier", "B"))).isEmpty();
    assertThat(Literal.of(List.of("decision", "tier"), Map.of("decision", "REJECT", "tier", List.of("B")))).isEmpty();
  }

  @Test
  void findsAValueInAnyVariableOfADecision() {
    assertThat(Literal.holds("\"REJECT\"", "REJECT")).isTrue();
    assertThat(Literal.holds("false", "false")).isTrue();
    assertThat(Literal.holds("2500", "2500")).isTrue();
    assertThat(Literal.holds("{\"decision\":\"REJECT\",\"tier\":null}", "REJECT")).isTrue();
    assertThat(Literal.holds("{\"decision\":\"APPROVE\",\"tier\":null}", "REJECT")).isFalse();
    assertThat(Literal.holds("{\"decision\":\"APPROVE\",\"tier\":null}", "null")).isFalse();
    assertThat(Literal.holds("2", "2.0")).isTrue();
    assertThat(Literal.holds("12345678.5", "12345678.5")).isTrue();
    assertThat(Literal.holds("2", "two")).isFalse();
  }

  @Test
  void aProcessValueIsTheSameDecisionWhateverItsNotation() {
    assertThat(Literal.isSame("\"APPROVE\"", "APPROVE")).isTrue();
    assertThat(Literal.isSame("\"APPROVE\"", "REJECT")).isFalse();
    assertThat(Literal.isSame("2", 2.0)).isTrue();
    assertThat(Literal.isSame("2", "2")).isFalse();
    assertThat(Literal.isSame("true", true)).isTrue();

    String several = "{\"days\":2,\"decision\":\"APPROVE\",\"tier\":null}";
    assertThat(Literal.isSame(several, Map.of("decision", "APPROVE", "days", 2.0))).isTrue();
    assertThat(Literal.isSame(several, Map.of("decision", "APPROVE", "days", 3))).isFalse();
    assertThat(Literal.isSame(several, Map.of("decision", "APPROVE", "days", 2, "tier", "A"))).isFalse();
    assertThat(Literal.isSame(several, Map.of("decision", "APPROVE", "days", 2, "refund", 900))).isFalse();
    assertThat(Literal.isSame(several, "APPROVE")).isFalse();
  }
}
