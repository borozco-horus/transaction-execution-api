package transactions.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record Transaction(
    UUID id,
    String accountId,
    TransactionType type,
    BigDecimal amount,
    String currency,
    String description,
    TransactionStatus status,
    Instant createdAt) {

  public static Transaction pending(
      UUID id, String accountId, TransactionOrder order, String description, Instant createdAt) {
    return new Transaction(
        id,
        accountId,
        order.type(),
        order.amount(),
        order.currency(),
        description,
        TransactionStatus.PENDING,
        createdAt);
  }
}
