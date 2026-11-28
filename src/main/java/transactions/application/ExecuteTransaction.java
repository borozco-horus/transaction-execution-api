package transactions.application;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.UUID;
import transactions.domain.Transaction;
import transactions.domain.TransactionOrder;
import transactions.domain.TransactionType;

public class ExecuteTransaction {

  private final TransactionRepository repository;
  private final TransactionProvider provider;
  private final Clock clock;

  public ExecuteTransaction(
      TransactionRepository repository, TransactionProvider provider, Clock clock) {
    this.repository = repository;
    this.provider = provider;
    this.clock = clock;
  }

  public Transaction execute(
      String accountId,
      TransactionType type,
      BigDecimal amount,
      String currency,
      String description) {
    var order = new TransactionOrder(type, amount, currency);
    var pending =
        Transaction.pending(UUID.randomUUID(), accountId, order, description, clock.instant());
    repository.insert(pending);
    var completed =
        switch (provider.execute(pending)) {
          case ProviderOutcome.Approved approved ->
              pending.executed(approved.transactionId(), approved.balance(), approved.executedAt());
          case ProviderOutcome.Rejected rejected ->
              pending.rejected(rejected.code(), rejected.message());
          case ProviderOutcome.Unknown unknown -> pending.unknown();
          case ProviderOutcome.NotReached notReached -> pending.failed();
        };
    repository.updateIfPending(completed);
    return completed;
  }
}
