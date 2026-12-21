package dev.understudy.domain;

/** The request is fine, but too much of its kind is going on right now; the same request can succeed later. */
public class BusyException extends RuntimeException {

  public BusyException(String message) {
    super(message);
  }
}
