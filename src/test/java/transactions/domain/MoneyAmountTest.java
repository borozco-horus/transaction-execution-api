package transactions.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

// Expected values follow spec A1 and A2.
class MoneyAmountTest {

  @ParameterizedTest
  @CsvSource({
    "10, 10.00",
    "10.5, 10.50",
    "10.000, 10.00",
    "1E+3, 1000.00",
    "-0.01, -0.01",
    "0, 0.00",
    "99999999999999999.99, 99999999999999999.99",
    "-99999999999999999.99, -99999999999999999.99"
  })
  void keepsTheValueAtScaleTwoWithoutRounding(BigDecimal raw, String expected) {
    var amount = new MoneyAmount(raw).value();

    assertThat(amount.toPlainString()).isEqualTo(expected);
  }

  @ParameterizedTest
  @ValueSource(strings = {"10.001", "10.0010", "0.001", "-0.001", "1E-3"})
  void rejectsMoreThanTwoSignificantDecimals(BigDecimal raw) {
    assertViolation(raw, TransactionViolation.INVALID_AMOUNT_SCALE);
  }

  @ParameterizedTest
  @ValueSource(strings = {"100000000000000000", "-100000000000000000", "-1E+30", "1E+999999999"})
  void rejectsAValueOutsideNumeric19And2(BigDecimal raw) {
    assertViolation(raw, TransactionViolation.AMOUNT_OUT_OF_RANGE);
  }

  private static void assertViolation(BigDecimal raw, TransactionViolation expected) {
    assertThatThrownBy(() -> new MoneyAmount(raw))
        .isInstanceOfSatisfying(
            TransactionViolationException.class,
            e -> assertThat(e.violation()).isEqualTo(expected));
  }
}
