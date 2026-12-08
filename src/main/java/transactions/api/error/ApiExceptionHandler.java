package transactions.api.error;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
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
import transactions.domain.TransactionViolation;
import transactions.domain.TransactionViolationException;

@RestControllerAdvice
public class ApiExceptionHandler {

  private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);
  private static final int MAX_LOGGED_FRAMES = 50;
  // Spec D13: the accountId violations are request errors that keep the codes of the JSON-shape
  // checks; every other violation is its own code.
  private static final Map<TransactionViolation, RequestError> ACCOUNT_ID_CODES =
      Map.of(
          TransactionViolation.BLANK_ACCOUNT_ID, RequestError.MISSING_FIELD,
          TransactionViolation.ACCOUNT_ID_TOO_LONG, RequestError.FIELD_TOO_LONG,
          TransactionViolation.INVALID_ACCOUNT_ID, RequestError.INVALID_FIELD_VALUE);

  @ExceptionHandler(TransactionViolationException.class)
  ResponseEntity<ProblemDetail> violation(TransactionViolationException e) {
    if (ACCOUNT_ID_CODES.containsKey(e.violation())) {
      return badRequest(ACCOUNT_ID_CODES.get(e.violation()), "accountId");
    }
    var status = statusFor(e.violation());
    return ResponseEntity.status(status)
        .body(
            ProblemDetails.of(
                status, "Invalid transaction", codeFor(e.violation()), detailFor(e.violation())));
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

  // The body could not be read as a request: report the field when Jackson names one, never the
  // value or the parser message.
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

  // Spec D2 and AC 44: only a failure to reach the database counts as unavailable. The use case
  // handles database errors after the PENDING insert, so this one happened before any id existed.
  @ExceptionHandler(DataAccessResourceFailureException.class)
  ResponseEntity<ProblemDetail> databaseUnavailable(DataAccessResourceFailureException e) {
    log.error("Database unavailable: {}", describe(e));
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

  // Spec D7 and AC 49: Tomcat parses parameters lazily, here while the @RequestParam map is bound,
  // and throws this for any request-format error (bad percent-encoding, too many parameters). No
  // single parameter is to blame, so there is no field; the message can echo input, so it is
  // dropped.
  @ExceptionHandler(InvalidParameterException.class)
  ResponseEntity<ProblemDetail> undecodableQueryString(InvalidParameterException e) {
    return ResponseEntity.badRequest().body(BadRequestProblems.undecodableQueryString());
  }

  // Spec D10, D18 and AC 44: the exception type, the root cause type, the SQLState and the stack
  // frames of the root cause are logged. Messages from the database or the driver can echo row
  // values such as accountId, so no message is kept and the exception is never passed to the
  // logger.
  @ExceptionHandler(Exception.class)
  ResponseEntity<Object> unexpected(Exception e) {
    // Spring's own errors (404, 405, ...) keep their status, headers and body.
    if (e instanceof ErrorResponse spring) {
      return ResponseEntity.status(spring.getStatusCode())
          .headers(spring.getHeaders())
          .body(spring.getBody());
    }
    log.error("Unexpected error: {}{}", describe(e), rootCauseFrames(e));
    return ResponseEntity.internalServerError()
        .body(
            ProblemDetails.of(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "Internal error",
                "INTERNAL_ERROR",
                "An unexpected error occurred."));
  }

  // Spec D18: types and the SQLState only, never a message or a value.
  private static String describe(Throwable error) {
    var chain = causeChain(error);
    var sqlState =
        chain.stream()
            .filter(SQLException.class::isInstance)
            .map(cause -> ((SQLException) cause).getSQLState())
            .findFirst()
            .orElse(null);
    return "errorType=%s, rootCauseType=%s, sqlState=%s"
        .formatted(
            error.getClass().getName(),
            chain.getLast().getClass().getName(),
            sqlState == null ? "-" : sqlState);
  }

  // Spec D18: class, method and line of each frame, never a message or a frame argument.
  private static String rootCauseFrames(Throwable error) {
    var frames = causeChain(error).getLast().getStackTrace();
    var text = new StringBuilder();
    for (var i = 0; i < Math.min(frames.length, MAX_LOGGED_FRAMES); i++) {
      text.append(
          "\nat %s.%s:%d"
              .formatted(
                  frames[i].getClassName(), frames[i].getMethodName(), frames[i].getLineNumber()));
    }
    return text.toString();
  }

  // A cause cycle ends the chain at the first repeated throwable.
  private static List<Throwable> causeChain(Throwable error) {
    var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
    var chain = new ArrayList<Throwable>();
    for (var cause = error; cause != null && seen.add(cause); cause = cause.getCause()) {
      chain.add(cause);
    }
    return chain;
  }

  private static String fieldOf(DatabindException e) {
    var path = e.getPath();
    return path.isEmpty() ? null : path.getFirst().getPropertyName();
  }

  private static ResponseEntity<ProblemDetail> badRequest(RequestError error, String field) {
    return ResponseEntity.badRequest().body(BadRequestProblems.of(error, field));
  }

  public static String codeFor(TransactionViolation violation) {
    var requestError = ACCOUNT_ID_CODES.get(violation);
    return requestError == null ? violation.name() : requestError.name();
  }

  // Spec D3: 422 only for business rules R5 to R7; scale and range are request errors.
  private static HttpStatus statusFor(TransactionViolation violation) {
    return switch (violation) {
      case AMOUNT_TOO_LOW, DEBIT_LIMIT_EXCEEDED, UNSUPPORTED_CURRENCY ->
          HttpStatus.UNPROCESSABLE_CONTENT;
      case INVALID_AMOUNT_SCALE, AMOUNT_OUT_OF_RANGE -> HttpStatus.BAD_REQUEST;
      case BLANK_ACCOUNT_ID, ACCOUNT_ID_TOO_LONG, INVALID_ACCOUNT_ID ->
          throw new IllegalArgumentException(violation.name());
    };
  }

  private static String detailFor(TransactionViolation violation) {
    return switch (violation) {
      case AMOUNT_TOO_LOW -> "amount must be greater than 1.00.";
      case DEBIT_LIMIT_EXCEEDED -> "A DEBIT amount must not exceed 10000.00.";
      case UNSUPPORTED_CURRENCY -> "Only MXN is accepted.";
      case INVALID_AMOUNT_SCALE -> "amount must have at most 2 decimal places.";
      case AMOUNT_OUT_OF_RANGE -> "amount is outside the supported range.";
      case BLANK_ACCOUNT_ID, ACCOUNT_ID_TOO_LONG, INVALID_ACCOUNT_ID ->
          throw new IllegalArgumentException(violation.name());
    };
  }
}
