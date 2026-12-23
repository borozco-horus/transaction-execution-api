package transactions.domain;

import java.math.BigDecimal;
import java.util.Objects;

public record TransactionOrder(TransactionType type, BigDecimal amount, String currency) {

  private static final BigDecimal MINIMUM_EXCLUSIVE = BigDecimal.ONE;
  private static final BigDecimal DEBIT_MAXIMUM = new BigDecimal("10000.00");
  private static final String SUPPORTED_CURRENCY = "MXN";

  public TransactionOrder {
    Objects.requireNonNull(type, "type");
    Objects.requireNonNull(amount, "amount");
    Objects.requireNonNull(currency, "currency");
    amount = new MoneyAmount(amount).value();
    if (amount.compareTo(MINIMUM_EXCLUSIVE) <= 0) {
      throw new TransactionViolationException(TransactionViolation.AMOUNT_TOO_LOW);
    }
    if (type == TransactionType.DEBIT && amount.compareTo(DEBIT_MAXIMUM) > 0) {
      throw new TransactionViolationException(TransactionViolation.DEBIT_LIMIT_EXCEEDED);
    }
    if (!SUPPORTED_CURRENCY.equals(currency)) {
      throw new TransactionViolationException(TransactionViolation.UNSUPPORTED_CURRENCY);
    }
  }
}
