package transactions.api;

import java.net.URI;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import transactions.application.command.ExecuteTransactionCommand;
import transactions.application.command.ExecuteTransactionHandler;
import transactions.application.query.GetTransactionByIdHandler;
import transactions.application.query.GetTransactionByIdQuery;
import transactions.application.query.ListTransactionsHandler;
import transactions.application.query.ListTransactionsQuery;
import transactions.domain.Transaction;
import transactions.domain.TransactionStatus;

@RestController
@RequestMapping("/transactions")
class TransactionController {

  private static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";
  private static final String INVALID_IDEMPOTENCY_KEY = "INVALID_IDEMPOTENCY_KEY";
  private static final int MAX_IDEMPOTENCY_KEY_LENGTH = 64;
  // UUID.fromString accepts "1-1-1-1-1", so the canonical 8-4-4-4-12 form is checked first.
  private static final Pattern CANONICAL_UUID =
      Pattern.compile(
          "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

  private final ExecuteTransactionHandler executeTransactionHandler;
  private final GetTransactionByIdHandler getTransactionByIdHandler;
  private final ListTransactionsHandler listTransactionsHandler;

  TransactionController(
      ExecuteTransactionHandler executeTransactionHandler,
      GetTransactionByIdHandler getTransactionByIdHandler,
      ListTransactionsHandler listTransactionsHandler) {
    this.executeTransactionHandler = executeTransactionHandler;
    this.getTransactionByIdHandler = getTransactionByIdHandler;
    this.listTransactionsHandler = listTransactionsHandler;
  }

  @GetMapping
  TransactionPageResponse list(@RequestParam MultiValueMap<String, String> parameters) {
    var query = new TransactionQueryParameters(parameters);
    var page =
        listTransactionsHandler.handle(
            new ListTransactionsQuery(query.filter(), query.page(), query.limit()));
    return TransactionPageResponse.from(page, query.page(), query.limit());
  }

  @GetMapping("/{id}")
  ResponseEntity<Object> get(@PathVariable String id) {
    if (!CANONICAL_UUID.matcher(id).matches()) {
      throw new InvalidRequestException("INVALID_TRANSACTION_ID", null);
    }
    return getTransactionByIdHandler
        .handle(new GetTransactionByIdQuery(UUID.fromString(id)))
        .<ResponseEntity<Object>>map(found -> ResponseEntity.ok(TransactionResponse.from(found)))
        .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND).body(transactionNotFound()));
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

  private static ProblemDetail transactionNotFound() {
    var problem =
        ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "The transaction was not found.");
    problem.setTitle("Transaction not found");
    problem.setProperty("code", "TRANSACTION_NOT_FOUND");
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
