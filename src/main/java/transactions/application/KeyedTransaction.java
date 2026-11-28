package transactions.application;

import transactions.domain.Transaction;

public record KeyedTransaction(Transaction transaction, byte[] requestHash) {}
