package transactions.application;

import java.math.BigDecimal;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import transactions.domain.AccountId;
import transactions.domain.Transaction;
import transactions.domain.TransactionOrder;
import transactions.domain.TransactionType;

// Log lines carry only the id, the outcome, the provider transaction id and the exception type:
// exception messages from the database can echo row values such as accountId (spec D10).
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
      AccountId accountId,
      TransactionType type,
      BigDecimal amount,
      String currency,
      String description,
      String idempotencyKey) {
    var order = new TransactionOrder(type, amount, currency);
    var pending =
        Transaction.pending(
            UUID.randomUUID(), accountId, order, description, toMicros(clock.instant()));
    if (idempotencyKey == null) {
      repository.insert(pending);
    } else {
      var requestHash = RequestHash.of(accountId.value(), order, description);
      if (!repository.insertIfKeyAbsent(pending, idempotencyKey, requestHash)) {
        return storedForKey(idempotencyKey, requestHash);
      }
    }
    var completed =
        switch (callProvider(pending)) {
          case ProviderOutcome.Approved approved ->
              pending.executed(
                  approved.transactionId(), approved.balance(), toMicros(approved.executedAt()));
          case ProviderOutcome.Rejected rejected ->
              pending.rejected(rejected.code(), rejected.message());
          case ProviderOutcome.Unknown unknown -> pending.unknown();
          case ProviderOutcome.NotReached notReached -> pending.failed();
        };
    boolean updated;
    try {
      updated = repository.updateIfPending(completed);
    } catch (RuntimeException e) {
      log.error(
          "Final save failed, transaction stays PENDING: id={}, outcome={},"
              + " providerTransactionId={}, errorType={}",
          pending.id(),
          completed.status(),
          completed.providerTransactionId(),
          e.getClass().getName());
      return pending;
    }
    if (updated) {
      return completed;
    }
    return persistedAfterMissedUpdate(pending, completed);
  }

  private Transaction storedForKey(String idempotencyKey, byte[] requestHash) {
    var stored = repository.findByIdempotencyKey(idempotencyKey).orElseThrow();
    if (!MessageDigest.isEqual(stored.requestHash(), requestHash)) {
      throw new IdempotencyKeyReusedException();
    }
    return stored.transaction();
  }

  // Spec D6: after the PENDING insert the request may already have reached the provider, so an
  // unexpected failure of the adapter is a doubt, not a 500 that leaves the row PENDING. Errors
  // (Throwable that is not an Exception) are not classified.
  private ProviderOutcome callProvider(Transaction pending) {
    try {
      return provider.execute(pending);
    } catch (RuntimeException e) {
      log.error(
          "Provider call failed, outcome classified UNKNOWN: id={}, errorType={}",
          pending.id(),
          e.getClass().getName());
      return new ProviderOutcome.Unknown();
    }
  }

  // Spec D10: nothing is overwritten. The response follows the persisted row, or stays PENDING
  // when the row cannot be read or is still PENDING.
  private Transaction persistedAfterMissedUpdate(Transaction pending, Transaction completed) {
    Optional<Transaction> persisted;
    try {
      persisted = repository.findById(pending.id());
    } catch (RuntimeException e) {
      log.warn(
          "Final update matched no PENDING row and the re-read failed: id={}, outcome={},"
              + " providerTransactionId={}, errorType={}",
          pending.id(),
          completed.status(),
          completed.providerTransactionId(),
          e.getClass().getName());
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

  // Spec A7: truncated, never rounded, so the response matches what PostgreSQL stores.
  private static Instant toMicros(Instant instant) {
    return instant.truncatedTo(ChronoUnit.MICROS);
  }
}
