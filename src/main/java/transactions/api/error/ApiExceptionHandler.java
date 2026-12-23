package transactions.api.error;

import org.apache.tomcat.util.http.InvalidParameterException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.exc.UnrecognizedPropertyException;
import transactions.application.command.IdempotencyKeyReusedException;
import transactions.domain.TransactionViolationException;

@RestControllerAdvice
public class ApiExceptionHandler {

  private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

  @ExceptionHandler(TransactionViolationException.class)
  ResponseEntity<ProblemDetail> violation(TransactionViolationException e) {
    var problem = ViolationProblems.of(e.violation());
    return ResponseEntity.status(problem.getStatus()).body(problem);
  }

  @ExceptionHandler(IdempotencyKeyReusedException.class)
  ResponseEntity<ProblemDetail> idempotencyKeyReused(IdempotencyKeyReusedException e) {
    return ResponseEntity.status(HttpStatus.CONFLICT)
        .body(
            ProblemDetails.of(
                HttpStatus.CONFLICT,
                "Idempotency key reused",
                "IDEMPOTENCY_KEY_REUSED",
                "The Idempotency-Key was already used with a different request."));
  }

  @ExceptionHandler(ProviderNotReachedException.class)
  ResponseEntity<ProblemDetail> providerNotReached(ProviderNotReachedException e) {
    var problem =
        ProblemDetails.of(
            HttpStatus.SERVICE_UNAVAILABLE,
            "Provider not reached",
            "PROVIDER_NOT_REACHED",
            "The provider was not reached; the transaction was not executed.");
    problem.setProperty("transactionId", e.transactionId());
    return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(problem);
  }

  @ExceptionHandler(TransactionNotFoundException.class)
  ResponseEntity<ProblemDetail> transactionNotFound(TransactionNotFoundException e) {
    return ResponseEntity.status(HttpStatus.NOT_FOUND)
        .body(
            ProblemDetails.of(
                HttpStatus.NOT_FOUND,
                "Transaction not found",
                "TRANSACTION_NOT_FOUND",
                "The transaction was not found."));
  }

  @ExceptionHandler(InvalidRequestException.class)
  ResponseEntity<ProblemDetail> invalidRequest(InvalidRequestException e) {
    return badRequest(e.error(), e.field());
  }

  @ExceptionHandler(HttpMessageNotReadableException.class)
  ResponseEntity<ProblemDetail> unreadable(HttpMessageNotReadableException e) {
    return switch (e.getCause()) {
      case UnrecognizedPropertyException unknown ->
          badRequest(RequestError.UNKNOWN_FIELD, unknown.getPropertyName());
      case DatabindException databind when fieldOf(databind) != null ->
          badRequest(RequestError.INVALID_FIELD_VALUE, fieldOf(databind));
      case null, default -> badRequest(RequestError.MALFORMED_REQUEST, null);
    };
  }

  @ExceptionHandler(DataAccessResourceFailureException.class)
  ResponseEntity<ProblemDetail> databaseUnavailable(DataAccessResourceFailureException e) {
    log.error("Database unavailable: {}", ErrorLogDescription.of(e));
    return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
        .body(
            ProblemDetails.of(
                HttpStatus.SERVICE_UNAVAILABLE,
                "Service unavailable",
                "SERVICE_UNAVAILABLE",
                "The service is temporarily unavailable."));
  }

  @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
  ResponseEntity<ProblemDetail> unsupportedMediaType(HttpMediaTypeNotSupportedException e) {
    return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
        .body(
            ProblemDetails.of(
                HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                "Unsupported media type",
                "UNSUPPORTED_MEDIA_TYPE",
                "The request body must be application/json."));
  }

  // Tomcat parses the query string lazily, while @RequestParam is bound. Its message can echo
  // input.
  @ExceptionHandler(InvalidParameterException.class)
  ResponseEntity<ProblemDetail> undecodableQueryString(InvalidParameterException e) {
    return ResponseEntity.badRequest().body(BadRequestProblems.undecodableQueryString());
  }

  @ExceptionHandler(Exception.class)
  ResponseEntity<Object> unexpected(Exception e) {
    // Spring's own errors (404, 405, ...) keep their status, headers and body.
    if (e instanceof ErrorResponse spring) {
      return ResponseEntity.status(spring.getStatusCode())
          .headers(spring.getHeaders())
          .body(spring.getBody());
    }
    log.error("Unexpected error: {}", ErrorLogDescription.withRootCauseFrames(e));
    return ResponseEntity.internalServerError()
        .body(
            ProblemDetails.of(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "Internal error",
                "INTERNAL_ERROR",
                "An unexpected error occurred."));
  }

  private static String fieldOf(DatabindException e) {
    var path = e.getPath();
    return path.isEmpty() ? null : path.getFirst().getPropertyName();
  }

  private static ResponseEntity<ProblemDetail> badRequest(RequestError error, String field) {
    return ResponseEntity.badRequest().body(BadRequestProblems.of(error, field));
  }
}
