package dev.understudy.api;

import dev.understudy.domain.BusyException;
import dev.understudy.domain.ConflictException;
import dev.understudy.domain.NotFoundException;
import io.camunda.client.api.command.ClientException;
import io.camunda.client.api.command.ClientHttpException;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Answers every API error with an RFC 9457 problem detail, so the dashboard and scripts get one
 * error shape. Domain exceptions carry messages written for people and are passed on; anything
 * unexpected is logged here and answered without internals, never with a stack trace.
 */
@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

  private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

  /** Problem detail property listing what blocks a request, e.g. the unmet graduation thresholds. */
  static final String REASONS = "reasons";

  @ExceptionHandler(NotFoundException.class)
  ProblemDetail notFound(NotFoundException e) {
    return problem(HttpStatus.NOT_FOUND, "Not found", e.getMessage());
  }

  @ExceptionHandler(ConflictException.class)
  ProblemDetail conflict(ConflictException e) {
    ProblemDetail problem = problem(HttpStatus.CONFLICT, "Not possible right now", e.getMessage());
    problem.setProperty(REASONS, e.reasons());
    return problem;
  }

  @ExceptionHandler(BusyException.class)
  ResponseEntity<ProblemDetail> busy(BusyException e) {
    return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).header(HttpHeaders.RETRY_AFTER, "60")
        .body(problem(HttpStatus.TOO_MANY_REQUESTS, "Busy", e.getMessage()));
  }

  /** Raised by the security filter chain with a reason written for people (wrong role, CSRF, cross-site). */
  @ExceptionHandler(AccessDeniedException.class)
  ProblemDetail forbidden(AccessDeniedException e) {
    return problem(HttpStatus.FORBIDDEN, "Forbidden", e.getMessage());
  }

  @ExceptionHandler(IllegalArgumentException.class)
  ProblemDetail badRequest(IllegalArgumentException e) {
    return problem(HttpStatus.BAD_REQUEST, "Bad request", e.getMessage());
  }

  /**
   * The cluster was unreachable or refused a call. Its answer can describe the cluster's internals,
   * so it goes to the log, and the client learns only that the upstream call failed.
   */
  @ExceptionHandler(ClientException.class)
  ProblemDetail camunda(ClientException e) {
    log.warn("Call to the Camunda cluster failed: {}", e.getMessage(), e);
    Integer status = e instanceof ClientHttpException http ? http.code() : null;
    ProblemDetail problem = problem(HttpStatus.BAD_GATEWAY, "Camunda cluster error",
        status != null && (status == 401 || status == 403)
            ? "Camunda refused the request: the account Understudy uses there lacks the permission for it."
            : "The Camunda cluster could not be reached or rejected the request; see Understudy's log for details.");
    if (status != null) {
      problem.setProperty("camundaStatus", status);
    }
    return problem;
  }

  @ExceptionHandler(Exception.class)
  ProblemDetail unexpected(Exception e) {
    log.error("Unexpected error while handling an API request", e);
    return problem(HttpStatus.INTERNAL_SERVER_ERROR, "Unexpected error",
        "The request failed unexpectedly; see Understudy's log for details.");
  }

  /** Names every invalid field, so a client can fix its request without guessing. */
  @Override
  protected ResponseEntity<Object> handleMethodArgumentNotValid(
      MethodArgumentNotValidException e, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
    String detail = e.getBindingResult().getFieldErrors().stream()
        .map(error -> error.getField() + ": " + error.getDefaultMessage())
        .sorted()
        .collect(Collectors.joining("; "));
    return ResponseEntity.status(status).headers(headers).body(problem(HttpStatus.BAD_REQUEST, "Invalid request", detail));
  }

  private static ProblemDetail problem(HttpStatus status, String title, String detail) {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
    problem.setTitle(title);
    return problem;
  }
}
