package transactions.application;

import transactions.domain.Transaction;

public interface TransactionProvider {

  void execute(Transaction pending);
}
