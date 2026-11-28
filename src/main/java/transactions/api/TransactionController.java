package transactions.api;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import transactions.application.ExecuteTransaction;
import transactions.domain.Transaction;
import transactions.domain.TransactionStatus;

@RestController
@RequestMapping("/transactions")
class TransactionController {

  private static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";

  private final ExecuteTransaction executeTransaction;

  TransactionController(ExecuteTransaction executeTransaction) {
    this.executeTransaction = executeTransaction;
  }

  @PostMapping
  ResponseEntity<Object> execute(
      @RequestBody(required = false) ExecuteTransactionRequest request,
      @RequestHeader HttpHeaders headers) {
    if (request == null) {
      throw new InvalidRequestException("MALFORMED_REQUEST", null);
    }
    request.requireFields();
    var idempotencyKeys = headers.get(IDEMPOTENCY_KEY_HEADER);
    var idempotencyKey = idempotencyKeys == null ? null : idempotencyKeys.getFirst();
    var transaction =
        executeTransaction.execute(
            request.accountId(),
            request.transactionType(),
            request.amount(),
            request.currency(),
            request.description(),
            idempotencyKey);
    var status = statusFor(transaction.status());
    if (transaction.status() == TransactionStatus.FAILED) {
      return ResponseEntity.status(status).body(providerNotReached(transaction, status));
    }
    return ResponseEntity.status(status).body(TransactionResponse.from(transaction));
  }

  private static ProblemDetail providerNotReached(Transaction transaction, HttpStatus status) {
    var problem =
        ProblemDetail.forStatusAndDetail(
            status, "The provider was not reached; the transaction was not executed.");
    problem.setTitle("Provider not reached");
    problem.setProperty("code", "PROVIDER_NOT_REACHED");
    problem.setProperty("transactionId", transaction.id());
    return problem;
  }

  // Spec D2.
  private static HttpStatus statusFor(TransactionStatus status) {
    return switch (status) {
      case EXECUTED, REJECTED -> HttpStatus.CREATED;
      case UNKNOWN, PENDING -> HttpStatus.ACCEPTED;
      case FAILED -> HttpStatus.SERVICE_UNAVAILABLE;
    };
  }
}
