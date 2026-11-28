package transactions.domain;

public class BusinessRuleException extends RuntimeException {

  private final BusinessRuleViolation violation;

  public BusinessRuleException(BusinessRuleViolation violation) {
    super(violation.name());
    this.violation = violation;
  }

  public BusinessRuleViolation violation() {
    return violation;
  }
}
