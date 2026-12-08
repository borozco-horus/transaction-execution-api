package transactions.application.query;

import java.util.List;
import transactions.domain.Transaction;

public class ListTransactionsHandler {

  private final TransactionQueryRepository repository;

  public ListTransactionsHandler(TransactionQueryRepository repository) {
    this.repository = repository;
  }

  // One extra row tells whether a next page exists without a total count (spec D7).
  public TransactionPage handle(ListTransactionsQuery query) {
    long offset = (long) (query.page() - 1) * query.limit();
    List<Transaction> rows = repository.findPage(query.filter(), offset, query.limit() + 1);
    boolean hasNext = rows.size() > query.limit();
    return new TransactionPage(hasNext ? rows.subList(0, query.limit()) : rows, hasNext);
  }
}
