package dev.understudy.reader;

/** The language model could not be reached or did not answer in the agreed form. */
public class ReaderException extends RuntimeException {

  public ReaderException(String message) {
    super(message);
  }
}
