package transactions.domain;

import java.math.BigDecimal;

public record TransactionOrder(TransactionType type, BigDecimal amount, String currency) {

  private static final BigDecimal MINIMUM_EXCLUSIVE = BigDecimal.ONE;
  private static final BigDecimal DEBIT_MAXIMUM = new BigDecimal("10000.00");

  public TransactionOrder {
    if (amount.compareTo(MINIMUM_EXCLUSIVE) <= 0) {
      throw new BusinessRuleException(BusinessRuleViolation.AMOUNT_TOO_LOW);
    }
    if (type == TransactionType.DEBIT && amount.compareTo(DEBIT_MAXIMUM) > 0) {
      throw new BusinessRuleException(BusinessRuleViolation.DEBIT_LIMIT_EXCEEDED);
    }
  }
}
