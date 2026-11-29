package transactions.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

public record TransactionOrder(TransactionType type, BigDecimal amount, String currency) {

  public static final int MONEY_SCALE = 2;
  public static final BigDecimal NUMERIC_19_2_MAXIMUM = new BigDecimal("99999999999999999.99");
  private static final BigDecimal MINIMUM_EXCLUSIVE = BigDecimal.ONE;
  private static final BigDecimal DEBIT_MAXIMUM = new BigDecimal("10000.00");
  private static final String SUPPORTED_CURRENCY = "MXN";

  public TransactionOrder {
    Objects.requireNonNull(type, "type");
    Objects.requireNonNull(amount, "amount");
    Objects.requireNonNull(currency, "currency");
    // Amounts are never rounded (spec A1): trailing zeros are dropped, any other extra decimal is
    // rejected, so UNNECESSARY below cannot throw.
    if (amount.stripTrailingZeros().scale() > MONEY_SCALE) {
      throw new TransactionViolationException(TransactionViolation.INVALID_AMOUNT_SCALE);
    }
    // Checked before setScale, which throws ArithmeticException for exponents such as 1E+999999999.
    if (amount.abs().compareTo(NUMERIC_19_2_MAXIMUM) > 0) {
      throw new TransactionViolationException(TransactionViolation.AMOUNT_OUT_OF_RANGE);
    }
    amount = amount.setScale(MONEY_SCALE, RoundingMode.UNNECESSARY);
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
