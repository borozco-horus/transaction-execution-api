package transactions.domain;

public enum TransactionStatus {
  PENDING,
  EXECUTED,
  REJECTED,
  UNKNOWN,
  FAILED;

  public boolean canTransitionTo(TransactionStatus next) {
    return (this == PENDING && next != PENDING) || (this == FAILED && next == PENDING);
  }
}
