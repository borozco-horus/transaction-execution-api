package transactions.application;

import java.util.ArrayList;
import java.util.List;
import transactions.domain.Transaction;

class RecordingTransactionProvider implements TransactionProvider {

  private final InMemoryTransactionRepository repository;
  private final List<Transaction> requests = new ArrayList<>();
  private List<Transaction> rowsStoredAtCallTime = List.of();

  RecordingTransactionProvider(InMemoryTransactionRepository repository) {
    this.repository = repository;
  }

  @Override
  public void execute(Transaction pending) {
    requests.add(pending);
    rowsStoredAtCallTime = repository.rows();
  }

  List<Transaction> requests() {
    return List.copyOf(requests);
  }

  List<Transaction> rowsStoredAtCallTime() {
    return rowsStoredAtCallTime;
  }
}
