package transactions.api;

import java.net.URI;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import transactions.api.error.InvalidRequestException;
import transactions.api.error.ProviderNotReachedException;
import transactions.api.error.RequestError;
import transactions.api.request.ExecuteTransactionRequest;
import transactions.api.request.IdempotencyKeyHeader;
import transactions.api.response.TransactionResponse;
import transactions.application.command.ExecuteTransactionHandler;
import transactions.domain.Transaction;

@RestController
@RequestMapping("/transactions")
class TransactionCommandController {

  private final ExecuteTransactionHandler executeTransactionHandler;

  TransactionCommandController(ExecuteTransactionHandler executeTransactionHandler) {
    this.executeTransactionHandler = executeTransactionHandler;
  }

  @PostMapping
  ResponseEntity<TransactionResponse> execute(
      @RequestBody(required = false) ExecuteTransactionRequest request,
      @RequestHeader HttpHeaders headers) {
    if (request == null) {
      throw InvalidRequestException.of(RequestError.MALFORMED_REQUEST);
    }
    // Body errors are reported before header errors.
    var valid = request.validated();
    var command = valid.toCommand(IdempotencyKeyHeader.parse(headers));
    var transaction = executeTransactionHandler.handle(command);
    return ResponseEntity.status(successStatus(transaction))
        .location(URI.create("/transactions/" + transaction.id()))
        .body(TransactionResponse.from(transaction));
  }

  // Spec D2. FAILED has no success status: it is answered as an error with the transaction id.
  private static HttpStatus successStatus(Transaction transaction) {
    return switch (transaction.status()) {
      case EXECUTED, REJECTED -> HttpStatus.CREATED;
      case UNKNOWN, PENDING -> HttpStatus.ACCEPTED;
      case FAILED -> throw new ProviderNotReachedException(transaction.id());
    };
  }
}
