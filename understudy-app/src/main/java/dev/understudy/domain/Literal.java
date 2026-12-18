package dev.understudy.domain;

import java.math.BigDecimal;
import java.util.Optional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Canonical text form of a scalar process variable value: a JSON literal such as {@code "APPROVE"},
 * {@code true} or {@code 2500}. JSON literals for strings, numbers and booleans are also valid FEEL
 * literals, so the same text is a database value, a class label and a DMN output entry.
 */
public final class Literal {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private Literal() {}

  /** The literal for a string, number or boolean; empty for null, lists and objects. */
  public static Optional<String> of(Object value) {
    return switch (value) {
      case String text -> Optional.of(JSON.writeValueAsString(text));
      case Boolean bool -> Optional.of(bool.toString());
      case Number number -> Optional.of(canonical(number));
      case null, default -> Optional.empty();
    };
  }

  /** The FEEL/DMN type of a literal produced by {@link #of(Object)}. */
  public static String feelType(String literal) {
    if (literal.startsWith("\"")) {
      return "string";
    }
    return "true".equals(literal) || "false".equals(literal) ? "boolean" : "number";
  }

  /** 2, 2L and 2.0 must all mean the same decision, so numbers are normalised. */
  private static String canonical(Number number) {
    BigDecimal decimal = new BigDecimal(number.toString()).stripTrailingZeros();
    return decimal.toPlainString();
  }
}
