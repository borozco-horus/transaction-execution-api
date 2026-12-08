package transactions.application.command;

import transactions.domain.Transaction;

public record KeyedTransaction(Transaction transaction, byte[] requestHash) {}
