package transactions.application;

import java.util.Optional;
import java.util.UUID;
import transactions.domain.Transaction;

public interface TransactionRepository {

  void insert(Transaction pending);

  /** Returns whether a row was updated: only a row that is still PENDING is changed. */
  boolean updateIfPending(Transaction completed);

  Optional<Transaction> findById(UUID id);
}
