package transactions.application.command;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import transactions.domain.Transaction;

class RecordingTransactionProvider implements TransactionProvider {

  private final InMemoryTransactionCommandRepository repository;
  private final List<Transaction> requests = new ArrayList<>();
  private List<Transaction> rowsStoredAtCallTime = List.of();
  private ProviderOutcome outcome = new ProviderOutcome.Unknown("http-502");
  private Consumer<Transaction> duringCall = pending -> {};

  RecordingTransactionProvider(InMemoryTransactionCommandRepository repository) {
    this.repository = repository;
  }

  @Override
  public ProviderOutcome execute(Transaction pending) {
    requests.add(pending);
    rowsStoredAtCallTime = repository.rows();
    duringCall.accept(pending);
    return outcome;
  }

  void respondWith(ProviderOutcome outcome) {
    this.outcome = outcome;
  }

  void duringCall(Consumer<Transaction> action) {
    this.duringCall = action;
  }

  List<Transaction> requests() {
    return List.copyOf(requests);
  }

  List<Transaction> rowsStoredAtCallTime() {
    return rowsStoredAtCallTime;
  }
}
