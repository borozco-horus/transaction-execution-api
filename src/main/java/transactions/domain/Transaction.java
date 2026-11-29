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
    Instant createdAt,
    String providerTransactionId,
    BigDecimal balanceAfter,
    Instant executedAt,
    String rejectionCode,
    String rejectionMessage) {

  public static Transaction pending(
      UUID id, AccountId accountId, TransactionOrder order, String description, Instant createdAt) {
    return new Transaction(
        id,
        accountId.value(),
        order.type(),
        order.amount(),
        order.currency(),
        description,
        TransactionStatus.PENDING,
        createdAt,
        null,
        null,
        null,
        null,
        null);
  }

  public Transaction executed(
      String providerTransactionId, BigDecimal balanceAfter, Instant executedAt) {
    return complete(
        TransactionStatus.EXECUTED, providerTransactionId, balanceAfter, executedAt, null, null);
  }

  public Transaction rejected(String rejectionCode, String rejectionMessage) {
    return complete(TransactionStatus.REJECTED, null, null, null, rejectionCode, rejectionMessage);
  }

  public Transaction unknown() {
    return complete(TransactionStatus.UNKNOWN, null, null, null, null, null);
  }

  public Transaction failed() {
    return complete(TransactionStatus.FAILED, null, null, null, null, null);
  }

  public Transaction pendingAgain() {
    return complete(TransactionStatus.PENDING, null, null, null, null, null);
  }

  private Transaction complete(
      TransactionStatus next,
      String providerTransactionId,
      BigDecimal balanceAfter,
      Instant executedAt,
      String rejectionCode,
      String rejectionMessage) {
    if (!status.canTransitionTo(next)) {
      throw new IllegalStateException(
          "Transaction " + id + " cannot move from " + status + " to " + next);
    }
    return new Transaction(
        id,
        accountId,
        type,
        amount,
        currency,
        description,
        next,
        createdAt,
        providerTransactionId,
        balanceAfter,
        executedAt,
        rejectionCode,
        rejectionMessage);
  }
}
