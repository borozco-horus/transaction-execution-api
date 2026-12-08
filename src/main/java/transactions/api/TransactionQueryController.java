package transactions.api;

import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import transactions.api.error.TransactionNotFoundException;
import transactions.api.request.ListTransactionsParameters;
import transactions.api.request.TransactionIdPath;
import transactions.api.response.TransactionPageResponse;
import transactions.api.response.TransactionResponse;
import transactions.application.query.GetTransactionByIdHandler;
import transactions.application.query.GetTransactionByIdQuery;
import transactions.application.query.ListTransactionsHandler;

@RestController
@RequestMapping("/transactions")
class TransactionQueryController {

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
    var query = ListTransactionsParameters.parse(parameters);
    var page = listTransactionsHandler.handle(query);
    return TransactionPageResponse.from(page, query.page(), query.limit());
  }

  @GetMapping("/{id}")
  TransactionResponse get(@PathVariable String id) {
    return getTransactionByIdHandler
        .handle(new GetTransactionByIdQuery(TransactionIdPath.parse(id)))
        .map(TransactionResponse::from)
        .orElseThrow(TransactionNotFoundException::new);
  }
}
