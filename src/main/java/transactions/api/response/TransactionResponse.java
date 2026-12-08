package transactions.api.response;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import transactions.domain.Transaction;
import transactions.domain.TransactionStatus;
import transactions.domain.TransactionType;

public record TransactionResponse(
    UUID id,
    String accountId,
    TransactionType type,
    BigDecimal amount,
    String currency,
    String description,
    TransactionStatus status,
    String providerTransactionId,
    BigDecimal balanceAfter,
    Instant createdAt,
    Instant executedAt,
    String rejectionCode,
    String rejectionMessage) {

  public static TransactionResponse from(Transaction transaction) {
    return new TransactionResponse(
        transaction.id(),
        transaction.accountId(),
        transaction.type(),
        transaction.amount(),
        transaction.currency(),
        transaction.description(),
        transaction.status(),
        transaction.providerTransactionId(),
        transaction.balanceAfter(),
        transaction.createdAt(),
        transaction.executedAt(),
        transaction.rejectionCode(),
        transaction.rejectionMessage());
  }
}
