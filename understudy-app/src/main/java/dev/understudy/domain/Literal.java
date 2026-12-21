package dev.understudy.domain;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Canonical text form of a scalar process variable value: a JSON literal such as {@code "APPROVE"},
 * {@code true} or {@code 2500}. JSON literals for strings, numbers and booleans are also valid FEEL
 * literals, so the same text is a database value, a class label and a DMN output entry.
 *
 * <p>A decision made of several variables is one literal too: a JSON object such as {@code {"decision":"APPROVE",
 * "tier":"B"}}, which FEEL reads as a context.
 */
public final class Literal {

  /** Decimals are read exactly, so 12345678.5 is never compared as a rounded or differently written number. */
  private static final JsonMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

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

  /**
   * The literal for a decision written to the given variables. One variable gives its plain literal, several give an
   * object with the names in alphabetical order, so that the same decision always has the same text.
   *
   * @param names the variables, the main one first. The others may be unset, e.g. a tier after a rejection
   * @return empty when the main variable is unset, or any of them holds a list or an object
   */
  public static Optional<String> of(List<String> names, Map<String, ?> variables) {
    if (names.size() == 1) {
      return of(variables.get(names.getFirst()));
    }
    if (variables.get(names.getFirst()) == null) {
      return Optional.empty();
    }
    Map<String, String> parts = new TreeMap<>();
    for (String name : names) {
      Object value = variables.get(name);
      Optional<String> literal = value == null ? Optional.of("null") : of(value);
      if (literal.isEmpty()) {
        return Optional.empty();
      }
      parts.put(name, literal.get());
    }
    return Optional.of(parts.entrySet().stream()
        .map(part -> JSON.writeValueAsString(part.getKey()) + ":" + part.getValue())
        .collect(Collectors.joining(",", "{", "}")));
  }

  /** The variables a decision of several variables was written to; empty for a decision of one variable. */
  public static Set<String> names(String literal) {
    return literal.startsWith("{") ? Set.copyOf(JSON.readTree(literal).propertyNames()) : Set.of();
  }

  /** Whether the decision, or any of its variables, is the value with this text, e.g. {@code REJECT} or {@code false}. */
  public static boolean holds(String literal, String text) {
    JsonNode decision = JSON.readTree(literal);
    return decision.isObject()
        ? decision.valueStream().anyMatch(value -> isWrittenAs(value, text))
        : isWrittenAs(decision, text);
  }

  private static boolean isWrittenAs(JsonNode value, String text) {
    if (value.isNumber()) {
      try {
        return value.decimalValue().compareTo(new BigDecimal(text.strip())) == 0;
      } catch (NumberFormatException notANumber) {
        return false;
      }
    }
    return !value.isNull() && value.asString().equals(text);
  }

  /**
   * Whether a value a process holds is this decision. What counts is the meaning, not the notation: 2 is 2.0, the order
   * of an object's variables does not matter, and a variable that is null is the same as one that is absent.
   */
  public static boolean isSame(String literal, Object value) {
    return isSame(JSON.readTree(literal), JSON.valueToTree(value));
  }

  private static boolean isSame(JsonNode expected, JsonNode actual) {
    if (expected.isObject() && actual.isObject()) {
      Set<String> names = new HashSet<>(expected.propertyNames());
      names.addAll(actual.propertyNames());
      return names.stream().allMatch(name -> isSame(expected.path(name), actual.path(name)));
    }
    if (expected.isNumber() && actual.isNumber()) {
      return expected.decimalValue().compareTo(actual.decimalValue()) == 0;
    }
    boolean unset = expected.isNull() || expected.isMissingNode();
    return unset ? actual.isNull() || actual.isMissingNode() : expected.equals(actual);
  }

  /** The FEEL/DMN type of a literal, or null for a decision of several variables, whose column needs no type. */
  public static String feelType(String literal) {
    if (literal.startsWith("{")) {
      return null;
    }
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
