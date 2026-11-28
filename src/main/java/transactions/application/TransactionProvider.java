package transactions.application;

import transactions.domain.Transaction;

public interface TransactionProvider {

  ProviderOutcome execute(Transaction pending);
}
