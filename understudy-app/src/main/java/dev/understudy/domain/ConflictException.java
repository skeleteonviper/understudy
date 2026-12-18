package dev.understudy.domain;

import java.util.List;

/**
 * The request is valid but not allowed in the current state, e.g. graduating a task that has not
 * proven itself yet. Mapped to HTTP 409 with the reasons listed.
 */
public class ConflictException extends RuntimeException {

  private final List<String> reasons;

  public ConflictException(String message, List<String> reasons) {
    super(message);
    this.reasons = List.copyOf(reasons);
  }

  public ConflictException(String message) {
    this(message, List.of());
  }

  public List<String> reasons() {
    return reasons;
  }
}
