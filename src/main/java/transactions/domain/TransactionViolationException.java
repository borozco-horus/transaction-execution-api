package transactions.domain;

public class TransactionViolationException extends RuntimeException {

  private final TransactionViolation violation;

  public TransactionViolationException(TransactionViolation violation) {
    super(violation.name());
    this.violation = violation;
  }

  public TransactionViolation violation() {
    return violation;
  }
}
