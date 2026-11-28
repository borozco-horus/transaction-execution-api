package transactions.application;

import java.util.ArrayList;
import java.util.List;
import transactions.domain.Transaction;

class InMemoryTransactionRepository implements TransactionRepository {

  private final List<Transaction> rows = new ArrayList<>();

  @Override
  public void insert(Transaction pending) {
    rows.add(pending);
  }

  List<Transaction> rows() {
    return List.copyOf(rows);
  }
}
