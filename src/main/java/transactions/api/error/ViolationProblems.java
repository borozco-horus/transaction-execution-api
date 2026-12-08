package transactions.api.error;

import java.util.EnumMap;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import transactions.domain.TransactionViolation;

/**
 * The answer to each domain violation, one row per violation. Spec D3: 422 only for the business
 * rules R5 to R7; scale and range are request errors. Spec D13: the accountId violations keep the
 * codes of the JSON-shape checks.
 */
public final class ViolationProblems {

  private static final Map<TransactionViolation, Supplier<ProblemDetail>> PROBLEMS =
      new EnumMap<>(TransactionViolation.class);

  static {
    accountId(TransactionViolation.BLANK_ACCOUNT_ID, RequestError.MISSING_FIELD);
    accountId(TransactionViolation.ACCOUNT_ID_TOO_LONG, RequestError.FIELD_TOO_LONG);
    accountId(TransactionViolation.INVALID_ACCOUNT_ID, RequestError.INVALID_FIELD_VALUE);
    rule(
        TransactionViolation.INVALID_AMOUNT_SCALE,
        HttpStatus.BAD_REQUEST,
        "amount must have at most 2 decimal places.");
    rule(
        TransactionViolation.AMOUNT_OUT_OF_RANGE,
        HttpStatus.BAD_REQUEST,
        "amount is outside the supported range.");
    rule(
        TransactionViolation.AMOUNT_TOO_LOW,
        HttpStatus.UNPROCESSABLE_CONTENT,
        "amount must be greater than 1.00.");
    rule(
        TransactionViolation.DEBIT_LIMIT_EXCEEDED,
        HttpStatus.UNPROCESSABLE_CONTENT,
        "A DEBIT amount must not exceed 10000.00.");
    rule(
        TransactionViolation.UNSUPPORTED_CURRENCY,
        HttpStatus.UNPROCESSABLE_CONTENT,
        "Only MXN is accepted.");
    // A violation added to the domain without a row here stops the application at start-up.
    for (var violation : TransactionViolation.values()) {
      if (!PROBLEMS.containsKey(violation)) {
        throw new IllegalStateException("No problem defined for " + violation);
      }
    }
  }

  private ViolationProblems() {}

  static ProblemDetail of(TransactionViolation violation) {
    return PROBLEMS.get(violation).get();
  }

  public static String codeFor(TransactionViolation violation) {
    return String.valueOf(of(violation).getProperties().get("code"));
  }

  private static void accountId(TransactionViolation violation, RequestError error) {
    PROBLEMS.put(violation, () -> BadRequestProblems.of(error, "accountId"));
  }

  private static void rule(TransactionViolation violation, HttpStatus status, String detail) {
    PROBLEMS.put(
        violation,
        () -> ProblemDetails.of(status, "Invalid transaction", violation.name(), detail));
  }
}
