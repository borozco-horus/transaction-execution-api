package transactions.application;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import transactions.domain.Transaction;

public class QueryTransactions {

  private final TransactionRepository repository;

  public QueryTransactions(TransactionRepository repository) {
    this.repository = repository;
  }

  public TransactionPage query(TransactionFilter filter, int page, int limit) {
    long offset = (long) (page - 1) * limit;
    List<Transaction> rows = repository.find(filter, offset, limit + 1);
    boolean hasNext = rows.size() > limit;
    return new TransactionPage(hasNext ? rows.subList(0, limit) : rows, hasNext);
  }

  public Optional<Transaction> findById(UUID id) {
    return repository.findById(id);
  }
}
