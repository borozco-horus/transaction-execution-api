package transactions.api;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import transactions.domain.TransactionViolation;
import transactions.domain.TransactionViolationException;

@RestControllerAdvice
class ApiExceptionHandler {

  @ExceptionHandler(TransactionViolationException.class)
  ResponseEntity<ProblemDetail> violation(TransactionViolationException e) {
    var status = statusFor(e.violation());
    var problem = ProblemDetail.forStatusAndDetail(status, detailFor(e.violation()));
    problem.setTitle("Invalid transaction");
    problem.setProperty("code", e.violation().name());
    return ResponseEntity.status(status).body(problem);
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
