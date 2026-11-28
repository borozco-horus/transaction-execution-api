package transactions.domain;

import java.math.BigDecimal;

public record TransactionOrder(TransactionType type, BigDecimal amount, String currency) {

  private static final BigDecimal MINIMUM_EXCLUSIVE = BigDecimal.ONE;

  public TransactionOrder {
    if (amount.compareTo(MINIMUM_EXCLUSIVE) <= 0) {
      throw new BusinessRuleException(BusinessRuleViolation.AMOUNT_TOO_LOW);
    }
  }
}
