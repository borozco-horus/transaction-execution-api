package transactions.api;

import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import transactions.application.query.GetTransactionByIdHandler;
import transactions.application.query.GetTransactionByIdQuery;
import transactions.application.query.ListTransactionsHandler;
import transactions.application.query.ListTransactionsQuery;

@RestController
@RequestMapping("/transactions")
class TransactionQueryController {

  // UUID.fromString accepts "1-1-1-1-1", so the canonical 8-4-4-4-12 form is checked first.
  private static final Pattern CANONICAL_UUID =
      Pattern.compile(
          "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

  private final GetTransactionByIdHandler getTransactionByIdHandler;
  private final ListTransactionsHandler listTransactionsHandler;

  TransactionQueryController(
      GetTransactionByIdHandler getTransactionByIdHandler,
      ListTransactionsHandler listTransactionsHandler) {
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

  private static ProblemDetail transactionNotFound() {
    var problem =
        ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "The transaction was not found.");
    problem.setTitle("Transaction not found");
    problem.setProperty("code", "TRANSACTION_NOT_FOUND");
    return problem;
  }
}
