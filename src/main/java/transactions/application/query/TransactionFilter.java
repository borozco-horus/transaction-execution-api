package transactions.application.query;

import transactions.domain.TransactionStatus;
import transactions.domain.TransactionType;

// Null means no restriction on that field.
public record TransactionFilter(String accountId, TransactionStatus status, TransactionType type) {}
