package transactions.api;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import transactions.application.ExecuteTransaction;
import transactions.domain.TransactionStatus;

@RestController
@RequestMapping("/transactions")
class TransactionController {

  private final ExecuteTransaction executeTransaction;

  TransactionController(ExecuteTransaction executeTransaction) {
    this.executeTransaction = executeTransaction;
  }

  @PostMapping
  ResponseEntity<TransactionResponse> execute(@RequestBody ExecuteTransactionRequest request) {
    var transaction =
        executeTransaction.execute(
            request.accountId(),
            request.type(),
            request.amount(),
            request.currency(),
            request.description());
    return ResponseEntity.status(statusFor(transaction.status()))
        .body(TransactionResponse.from(transaction));
  }

  // Spec D2.
  private static HttpStatus statusFor(TransactionStatus status) {
    return switch (status) {
      case EXECUTED, REJECTED, FAILED -> HttpStatus.CREATED;
      case UNKNOWN, PENDING -> HttpStatus.ACCEPTED;
    };
  }
}
