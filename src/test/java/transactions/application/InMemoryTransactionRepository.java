package transactions.application;

import java.util.ArrayList;
import java.util.List;
import transactions.domain.Transaction;
import transactions.domain.TransactionStatus;

class InMemoryTransactionRepository implements TransactionRepository {

  private final List<Transaction> rows = new ArrayList<>();

  @Override
  public void insert(Transaction pending) {
    rows.add(pending);
  }

  @Override
  public void updateIfPending(Transaction completed) {
    for (int i = 0; i < rows.size(); i++) {
      Transaction current = rows.get(i);
      if (current.id().equals(completed.id()) && current.status() == TransactionStatus.PENDING) {
        rows.set(i, completed);
      }
    }
  }

  List<Transaction> rows() {
    return List.copyOf(rows);
  }
}
