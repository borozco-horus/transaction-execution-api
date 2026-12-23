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
import transactions.api.error.ProviderNotReachedException;
import transactions.api.request.ExecuteTransactionCommandMapper;
import transactions.api.request.ExecuteTransactionRequest;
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
      @RequestBody(required = false) ExecuteTransactionRequest body,
      @RequestHeader HttpHeaders headers) {
    var command = ExecuteTransactionCommandMapper.toCommand(body, headers);
    var transaction = executeTransactionHandler.handle(command);
    return switch (transaction.status()) {
      case EXECUTED, REJECTED -> respond(HttpStatus.CREATED, transaction);
      case UNKNOWN, PENDING -> respond(HttpStatus.ACCEPTED, transaction);
      case FAILED -> throw new ProviderNotReachedException(transaction.id());
    };
  }

  private static ResponseEntity<TransactionResponse> respond(
      HttpStatus status, Transaction transaction) {
    return ResponseEntity.status(status)
        .location(URI.create("/transactions/" + transaction.id()))
        .body(TransactionResponse.from(transaction));
  }
}
