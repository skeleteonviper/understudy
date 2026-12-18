package dev.understudy.domain;

import java.util.Objects;

/**
 * Identifies one user task in one process: the BPMN process id plus the user task's element id.
 * Its string form, {@code processId:elementId}, is used in the API, the database and BPMN headers.
 */
public record TaskRef(String processId, String elementId) {

  private static final char SEPARATOR = ':';

  public TaskRef {
    requireText(processId, "processId");
    requireText(elementId, "elementId");
  }

  /** Parses {@code processId:elementId}. BPMN ids cannot contain ':', so the split is unambiguous. */
  public static TaskRef parse(String value) {
    Objects.requireNonNull(value, "task reference");
    int separator = value.indexOf(SEPARATOR);
    if (separator <= 0 || separator == value.length() - 1) {
      throw new IllegalArgumentException(
          "Task reference must look like 'processId:elementId', got '" + value + "'");
    }
    return new TaskRef(value.substring(0, separator), value.substring(separator + 1));
  }

  /** A string safe to use in file names and XML ids: everything except [A-Za-z0-9_] becomes '_'. */
  public String slug() {
    return (processId + "__" + elementId).replaceAll("[^A-Za-z0-9_]", "_");
  }

  @Override
  public String toString() {
    return processId + SEPARATOR + elementId;
  }

  private static void requireText(String value, String name) {
    if (value == null || value.isBlank() || value.indexOf(SEPARATOR) >= 0) {
      throw new IllegalArgumentException(name + " must be a non-blank BPMN id without ':'");
    }
  }
}
