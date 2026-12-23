package transactions.application.command;

import transactions.domain.Transaction;

public interface TransactionProvider {

  ProviderOutcome execute(Transaction pending);
}
