package transactions.api;

import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.exc.UnrecognizedPropertyException;
import transactions.domain.TransactionViolation;
import transactions.domain.TransactionViolationException;

@RestControllerAdvice
class ApiExceptionHandler {

  private static final int MAX_FIELD_LENGTH = 64;

  @ExceptionHandler(TransactionViolationException.class)
  ResponseEntity<ProblemDetail> violation(TransactionViolationException e) {
    var status = statusFor(e.violation());
    var problem = ProblemDetail.forStatusAndDetail(status, detailFor(e.violation()));
    problem.setTitle("Invalid transaction");
    problem.setProperty("code", e.violation().name());
    return ResponseEntity.status(status).body(problem);
  }

  @ExceptionHandler(InvalidRequestException.class)
  ResponseEntity<ProblemDetail> invalidRequest(InvalidRequestException e) {
    return badRequest(e.code(), e.field());
  }

  // The body could not be read as a request: report the field when Jackson names one, never the
  // value or the parser message.
  @ExceptionHandler(HttpMessageNotReadableException.class)
  ResponseEntity<ProblemDetail> unreadable(HttpMessageNotReadableException e) {
    return switch (e.getCause()) {
      case UnrecognizedPropertyException unknown ->
          badRequest("UNKNOWN_FIELD", unknown.getPropertyName());
      case DatabindException databind when fieldOf(databind) != null ->
          badRequest("INVALID_FIELD_VALUE", fieldOf(databind));
      case null, default -> badRequest("MALFORMED_REQUEST", null);
    };
  }

  // Spec D2 and AC 44: only a failure to reach the database counts as unavailable. The use case
  // handles database errors after the PENDING insert, so this one happened before any id existed.
  @ExceptionHandler(DataAccessResourceFailureException.class)
  ResponseEntity<ProblemDetail> databaseUnavailable(DataAccessResourceFailureException e) {
    var problem =
        ProblemDetail.forStatusAndDetail(
            HttpStatus.SERVICE_UNAVAILABLE, "The service is temporarily unavailable.");
    problem.setTitle("Service unavailable");
    problem.setProperty("code", "SERVICE_UNAVAILABLE");
    return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(problem);
  }

  @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
  ResponseEntity<ProblemDetail> unsupportedMediaType(HttpMediaTypeNotSupportedException e) {
    var problem =
        ProblemDetail.forStatusAndDetail(
            HttpStatus.UNSUPPORTED_MEDIA_TYPE, "The request body must be application/json.");
    problem.setTitle("Unsupported media type");
    problem.setProperty("code", "UNSUPPORTED_MEDIA_TYPE");
    return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE).body(problem);
  }

  private static String fieldOf(DatabindException e) {
    var path = e.getPath();
    return path.isEmpty() ? null : path.getFirst().getPropertyName();
  }

  private static ResponseEntity<ProblemDetail> badRequest(String code, String field) {
    var problem =
        ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "The request is not valid.");
    problem.setTitle("Invalid request");
    problem.setProperty("code", code);
    if (field != null) {
      problem.setProperty("field", truncate(field));
    }
    return ResponseEntity.badRequest().body(problem);
  }

  // Spec D3: a field name comes from the client, so it is cut to 64 code points.
  private static String truncate(String field) {
    return field.codePointCount(0, field.length()) <= MAX_FIELD_LENGTH
        ? field
        : field.substring(0, field.offsetByCodePoints(0, MAX_FIELD_LENGTH));
  }

  // Spec D3: 422 only for business rules R5 to R7; scale and range are request errors.
  private static HttpStatus statusFor(TransactionViolation violation) {
    return switch (violation) {
      case AMOUNT_TOO_LOW, DEBIT_LIMIT_EXCEEDED, UNSUPPORTED_CURRENCY ->
          HttpStatus.UNPROCESSABLE_CONTENT;
      case INVALID_AMOUNT_SCALE, AMOUNT_OUT_OF_RANGE -> HttpStatus.BAD_REQUEST;
    };
  }

  private static String detailFor(TransactionViolation violation) {
    return switch (violation) {
      case AMOUNT_TOO_LOW -> "amount must be greater than 1.00.";
      case DEBIT_LIMIT_EXCEEDED -> "A DEBIT amount must not exceed 10000.00.";
      case UNSUPPORTED_CURRENCY -> "Only MXN is accepted.";
      case INVALID_AMOUNT_SCALE -> "amount must have at most 2 decimal places.";
      case AMOUNT_OUT_OF_RANGE -> "amount is outside the supported range.";
    };
  }
}
