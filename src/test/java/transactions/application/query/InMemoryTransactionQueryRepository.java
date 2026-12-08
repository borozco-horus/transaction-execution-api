package transactions.application.query;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import transactions.domain.Transaction;

class InMemoryTransactionQueryRepository implements TransactionQueryRepository {

  private final List<Transaction> rows = new ArrayList<>();
  private List<Transaction> page = List.of();
  private TransactionFilter lastFilter;
  private long lastOffset;
  private int lastLimit;

  @Override
  public Optional<Transaction> findById(UUID id) {
    return rows.stream().filter(row -> row.id().equals(id)).findFirst();
  }

  @Override
  public List<Transaction> findPage(TransactionFilter filter, long offset, int limit) {
    lastFilter = filter;
    lastOffset = offset;
    lastLimit = limit;
    return page;
  }

  void store(Transaction row) {
    rows.add(row);
  }

  // Returned as is: paging is the handler's job, so the fake does not apply offset or limit.
  void returnOnFindPage(List<Transaction> found) {
    page = List.copyOf(found);
  }

  TransactionFilter lastFilter() {
    return lastFilter;
  }

  long lastOffset() {
    return lastOffset;
  }

  int lastLimit() {
    return lastLimit;
  }
}
