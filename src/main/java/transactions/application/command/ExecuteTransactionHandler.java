package transactions.application.command;

import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import transactions.domain.Transaction;
import transactions.domain.TransactionOrder;
import transactions.domain.TransactionStatus;

// Log lines carry only the id, the outcome, the provider transaction id and the cause type of an
// UNKNOWN outcome (an HTTP status or an exception class name): exception messages from the
// database can echo row values such as accountId (spec D10).
public class ExecuteTransactionHandler {

  private static final Logger log = LoggerFactory.getLogger(ExecuteTransactionHandler.class);

  private final TransactionCommandRepository repository;
  private final TransactionProvider provider;
  private final Clock clock;

  public ExecuteTransactionHandler(
      TransactionCommandRepository repository, TransactionProvider provider, Clock clock) {
    this.repository = repository;
    this.provider = provider;
    this.clock = clock;
  }

  public Transaction handle(ExecuteTransactionCommand command) {
    var order = new TransactionOrder(command.type(), command.amount(), command.currency());
    Transaction pending =
        Transaction.pending(
            UUID.randomUUID(),
            command.accountId(),
            order,
            command.description(),
            toMicros(clock.instant()));
    if (command.idempotencyKey() == null) {
      repository.insert(pending);
    } else {
      var requestHash = RequestHash.of(command.accountId().value(), order, command.description());
      if (!repository.insertIfKeyAbsent(pending, command.idempotencyKey(), requestHash)) {
        var stored = storedForKey(command.idempotencyKey(), requestHash);
        if (stored.status() != TransactionStatus.FAILED) {
          return stored;
        }
        // Spec D20: one conditional update decides which replay re-attempts the transaction.
        if (!repository.markPendingIfFailed(stored.id())) {
          return repository.findById(stored.id()).orElseThrow();
        }
        pending = stored.pendingAgain();
      }
    }
    return callAndStore(pending);
  }

  private Transaction callAndStore(Transaction pending) {
    var completed =
        switch (callProvider(pending)) {
          case ProviderOutcome.Approved approved ->
              pending.executed(
                  approved.transactionId(), approved.balance(), toMicros(approved.executedAt()));
          case ProviderOutcome.Rejected rejected ->
              pending.rejected(rejected.code(), rejected.message());
          case ProviderOutcome.Unknown unknown -> {
            log.warn("Provider outcome UNKNOWN: id={}, cause={}", pending.id(), unknown.cause());
            yield pending.unknown();
          }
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

  // A conflict on the key means a committed row holds it: each repository statement is its own
  // committed transaction, ON CONFLICT DO NOTHING waits for an insert in progress, the next read
  // takes a new snapshot and rows are never deleted. A missing row means the data was changed
  // from outside; it surfaces as a 500.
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
      return new ProviderOutcome.Unknown(e.getClass().getName());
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
