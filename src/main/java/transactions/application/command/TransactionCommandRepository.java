package transactions.application.command;

import java.util.Optional;
import java.util.UUID;
import transactions.domain.Transaction;

public interface TransactionCommandRepository {

  void insert(Transaction pending);

  boolean insertIfKeyAbsent(Transaction pending, String idempotencyKey, byte[] requestHash);

  boolean updateIfPending(Transaction completed);

  boolean markPendingIfFailed(UUID id);

  Optional<Transaction> findById(UUID id);

  Optional<KeyedTransaction> findByIdempotencyKey(String idempotencyKey);
}
