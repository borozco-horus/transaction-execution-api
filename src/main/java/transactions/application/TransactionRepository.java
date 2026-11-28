package transactions.application;

import transactions.domain.Transaction;

public interface TransactionRepository {

  void insert(Transaction pending);

  void updateIfPending(Transaction completed);
}
