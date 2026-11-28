package transactions.application;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import transactions.domain.Transaction;
import transactions.domain.TransactionOrder;
import transactions.domain.TransactionType;

public class ExecuteTransaction {

  private static final Logger log = LoggerFactory.getLogger(ExecuteTransaction.class);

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
    if (repository.updateIfPending(completed)) {
      return completed;
    }
    return persistedAfterMissedUpdate(pending, completed);
  }

  // Spec D10: nothing is overwritten. The response follows the persisted row, or stays PENDING
  // when the row cannot be read or is still PENDING. Log lines never carry accountId or bodies.
  private Transaction persistedAfterMissedUpdate(Transaction pending, Transaction completed) {
    Optional<Transaction> persisted;
    try {
      persisted = repository.findById(pending.id());
    } catch (RuntimeException e) {
      log.warn(
          "Final update matched no PENDING row and the re-read failed: id={}, outcome={},"
              + " providerTransactionId={}",
          pending.id(),
          completed.status(),
          completed.providerTransactionId(),
          e);
      return pending;
    }
    log.warn(
        "Final update matched no PENDING row: id={}, outcome={}, providerTransactionId={},"
            + " persistedStatus={}",
        pending.id(),
        completed.status(),
        completed.providerTransactionId(),
        persisted.map(Transaction::status).orElse(null));
    return persisted.orElse(pending);
  }
}
