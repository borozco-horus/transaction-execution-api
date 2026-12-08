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
import transactions.application.command.ExecuteTransactionCommand;
import transactions.application.command.ExecuteTransactionHandler;
import transactions.domain.Transaction;
import transactions.domain.TransactionStatus;

@RestController
@RequestMapping("/transactions")
class TransactionCommandController {

  private static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";
  private static final String INVALID_IDEMPOTENCY_KEY = "INVALID_IDEMPOTENCY_KEY";
  private static final int MAX_IDEMPOTENCY_KEY_LENGTH = 64;

  private final ExecuteTransactionHandler executeTransactionHandler;

  TransactionCommandController(ExecuteTransactionHandler executeTransactionHandler) {
    this.executeTransactionHandler = executeTransactionHandler;
  }

  @PostMapping
  ResponseEntity<Object> execute(
      @RequestBody(required = false) ExecuteTransactionRequest request,
      @RequestHeader HttpHeaders headers) {
    if (request == null) {
      throw new InvalidRequestException(InvalidRequestException.MALFORMED_REQUEST, null);
    }
    var accountId = request.requireFields();
    var idempotencyKey = idempotencyKey(headers);
    var transaction =
        executeTransactionHandler.handle(
            new ExecuteTransactionCommand(
                accountId,
                request.transactionType(),
                request.amount(),
                request.currency(),
                request.description(),
                idempotencyKey));
    var status = statusFor(transaction.status());
    if (transaction.status() == TransactionStatus.FAILED) {
      return ResponseEntity.status(status).body(providerNotReached(transaction, status));
    }
    return ResponseEntity.status(status)
        .location(URI.create("/transactions/" + transaction.id()))
        .body(TransactionResponse.from(transaction));
  }

  // Raw field values are read because @RequestHeader String joins repeated fields with commas,
  // which would hide a second field and turn it into part of the key (spec D8).
  static String idempotencyKey(HttpHeaders headers) {
    var values = headers.get(IDEMPOTENCY_KEY_HEADER);
    if (values == null) {
      return null;
    }
    if (values.size() != 1) {
      throw new InvalidRequestException(INVALID_IDEMPOTENCY_KEY, null);
    }
    var key = values.getFirst();
    if (key.isEmpty() || key.length() > MAX_IDEMPOTENCY_KEY_LENGTH || !isPrintableAscii(key)) {
      throw new InvalidRequestException(INVALID_IDEMPOTENCY_KEY, null);
    }
    return key;
  }

  // Spec D8: 0x21 to 0x7E, so no space, control or non-ASCII character.
  private static boolean isPrintableAscii(String key) {
    return key.chars().allMatch(c -> c >= '!' && c <= '~');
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
