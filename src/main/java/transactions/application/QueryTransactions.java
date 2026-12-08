package transactions.application;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import transactions.application.query.TransactionFilter;
import transactions.application.query.TransactionPage;
import transactions.application.query.TransactionQueryRepository;
import transactions.domain.Transaction;

public class QueryTransactions {

  private final TransactionQueryRepository repository;

  public QueryTransactions(TransactionQueryRepository repository) {
    this.repository = repository;
  }

  public TransactionPage query(TransactionFilter filter, int page, int limit) {
    long offset = (long) (page - 1) * limit;
    List<Transaction> rows = repository.findPage(filter, offset, limit + 1);
    boolean hasNext = rows.size() > limit;
    return new TransactionPage(hasNext ? rows.subList(0, limit) : rows, hasNext);
  }

  public Optional<Transaction> findById(UUID id) {
    return repository.findById(id);
  }
}
