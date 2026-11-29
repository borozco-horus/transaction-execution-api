package transactions.application;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import transactions.domain.Transaction;

public interface TransactionRepository {

  void insert(Transaction pending);

  /** Inserts the row with its key and hash in one statement; returns false if the key is taken. */
  boolean insertIfKeyAbsent(Transaction pending, String idempotencyKey, byte[] requestHash);

  /** Returns whether a row was updated: only a row that is still PENDING is changed. */
  boolean updateIfPending(Transaction completed);

  /** Returns whether a row was changed: only a row that is still FAILED goes back to PENDING. */
  boolean markPendingIfFailed(UUID id);

  Optional<Transaction> findById(UUID id);

  Optional<KeyedTransaction> findByIdempotencyKey(String idempotencyKey);

  /** Returns at most {@code limit} rows ordered by createdAt descending, then id descending. */
  List<Transaction> find(TransactionFilter filter, long offset, int limit);
}
