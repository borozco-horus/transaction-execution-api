package transactions.api;

import java.net.URI;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import transactions.api.error.InvalidRequestException;
import transactions.api.error.ProblemDetails;
import transactions.api.error.RequestError;
import transactions.api.request.ExecuteTransactionRequest;
import transactions.api.request.IdempotencyKeyHeader;
import transactions.api.response.TransactionResponse;
import transactions.application.command.ExecuteTransactionHandler;
import transactions.domain.Transaction;
import transactions.domain.TransactionStatus;

@RestController
@RequestMapping("/transactions")
class TransactionCommandController {

  private final ExecuteTransactionHandler executeTransactionHandler;

  TransactionCommandController(ExecuteTransactionHandler executeTransactionHandler) {
    this.executeTransactionHandler = executeTransactionHandler;
  }

  @PostMapping
  ResponseEntity<Object> execute(
      @RequestBody(required = false) ExecuteTransactionRequest request,
      @RequestHeader HttpHeaders headers) {
    if (request == null) {
      throw InvalidRequestException.of(RequestError.MALFORMED_REQUEST);
    }
    // Body errors are reported before header errors.
    var valid = request.validated();
    var command = valid.toCommand(IdempotencyKeyHeader.parse(headers));
    var transaction = executeTransactionHandler.handle(command);
    var status = statusFor(transaction.status());
    if (transaction.status() == TransactionStatus.FAILED) {
      return ResponseEntity.status(status).body(providerNotReached(transaction, status));
    }
    return ResponseEntity.status(status)
        .location(URI.create("/transactions/" + transaction.id()))
        .body(TransactionResponse.from(transaction));
  }

  private static ProblemDetail providerNotReached(Transaction transaction, HttpStatus status) {
    var problem =
        ProblemDetails.of(
            status,
            "Provider not reached",
            "PROVIDER_NOT_REACHED",
            "The provider was not reached; the transaction was not executed.");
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
