package transactions.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

/**
 * An amount that a {@code NUMERIC(19,2)} column stores exactly. The value is kept at scale 2 and is
 * never rounded (spec A1, A2): trailing zeros are dropped, any other extra decimal is rejected.
 */
public record MoneyAmount(BigDecimal value) {

  private static final int SCALE = 2;
  private static final BigDecimal MAXIMUM = new BigDecimal("99999999999999999.99");

  public MoneyAmount {
    Objects.requireNonNull(value, "value");
    if (value.stripTrailingZeros().scale() > SCALE) {
      throw new TransactionViolationException(TransactionViolation.INVALID_AMOUNT_SCALE);
    }
    // Checked before setScale, which throws ArithmeticException for exponents such as 1E+999999999.
    if (value.abs().compareTo(MAXIMUM) > 0) {
      throw new TransactionViolationException(TransactionViolation.AMOUNT_OUT_OF_RANGE);
    }
    // The scale check above guarantees that UNNECESSARY cannot throw.
    value = value.setScale(SCALE, RoundingMode.UNNECESSARY);
  }
}
