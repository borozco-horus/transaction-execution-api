package transactions.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

class TransactionOrderTest {

  @ParameterizedTest
  @CsvSource({"CREDIT, 1.00", "CREDIT, 1.000", "DEBIT, 0.99", "CREDIT, 0", "DEBIT, -5.00"})
  void rejectsAmountOfOneOrLess(TransactionType type, BigDecimal amount) {
    assertThatThrownBy(() -> new TransactionOrder(type, amount, "MXN"))
        .isInstanceOfSatisfying(
            TransactionViolationException.class,
            e -> assertThat(e.violation()).isEqualTo(TransactionViolation.AMOUNT_TOO_LOW));
  }

  @ParameterizedTest
  @EnumSource(TransactionType.class)
  void acceptsAmountJustAboveOne(TransactionType type) {
    assertThatCode(() -> new TransactionOrder(type, new BigDecimal("1.01"), "MXN"))
        .doesNotThrowAnyException();
  }

  @ParameterizedTest
  @CsvSource({"DEBIT, 10000.00", "CREDIT, 10000.01", "CREDIT, 1000000.00"})
  void acceptsDebitUpToTheLimitAndCreditAboveIt(TransactionType type, BigDecimal amount) {
    assertThatCode(() -> new TransactionOrder(type, amount, "MXN")).doesNotThrowAnyException();
  }

  @ParameterizedTest
  @CsvSource({"10000.01", "10000.010", "1000000.00"})
  void rejectsDebitAboveTheLimit(BigDecimal amount) {
    assertThatThrownBy(() -> new TransactionOrder(TransactionType.DEBIT, amount, "MXN"))
        .isInstanceOfSatisfying(
            TransactionViolationException.class,
            e -> assertThat(e.violation()).isEqualTo(TransactionViolation.DEBIT_LIMIT_EXCEEDED));
  }

  @ParameterizedTest
  @CsvSource({"USD", "mxn", "Mxn", "'MXN '"})
  void rejectsAnyCurrencyOtherThanExactlyMxn(String currency) {
    assertThatThrownBy(
            () -> new TransactionOrder(TransactionType.CREDIT, new BigDecimal("1500.00"), currency))
        .isInstanceOfSatisfying(
            TransactionViolationException.class,
            e -> assertThat(e.violation()).isEqualTo(TransactionViolation.UNSUPPORTED_CURRENCY));
  }

  @ParameterizedTest
  @CsvSource({"10.001", "10.0010", "1500.999", "0.001"})
  void rejectsAmountWithMoreThanTwoSignificantDecimals(BigDecimal amount) {
    assertThatThrownBy(() -> new TransactionOrder(TransactionType.CREDIT, amount, "MXN"))
        .isInstanceOfSatisfying(
            TransactionViolationException.class,
            e -> assertThat(e.violation()).isEqualTo(TransactionViolation.INVALID_AMOUNT_SCALE));
  }

  @ParameterizedTest
  @CsvSource({"10.000, 10.00", "10.00, 10.00", "10.5, 10.50", "10, 10.00", "1E+3, 1000.00"})
  void normalizesAmountToScaleTwo(BigDecimal amount, String expected) {
    var order = new TransactionOrder(TransactionType.CREDIT, amount, "MXN");

    assertThat(order.amount()).isEqualTo(new BigDecimal(expected)).hasScaleOf(2);
  }

  @ParameterizedTest
  @CsvSource({
    "DEBIT, 0.50, USD, AMOUNT_TOO_LOW",
    "DEBIT, 10000.01, USD, DEBIT_LIMIT_EXCEEDED",
    "DEBIT, 0.001, USD, INVALID_AMOUNT_SCALE",
    "DEBIT, 10000.001, USD, INVALID_AMOUNT_SCALE",
    "CREDIT, 100000000000000000.001, USD, INVALID_AMOUNT_SCALE",
    "DEBIT, 100000000000000000.00, USD, AMOUNT_OUT_OF_RANGE",
    "DEBIT, -1E+30, USD, AMOUNT_OUT_OF_RANGE",
    "DEBIT, -99999999999999999.99, USD, AMOUNT_TOO_LOW"
  })
  void reportsTheFirstViolationInValidationOrder(
      TransactionType type, BigDecimal amount, String currency, TransactionViolation expected) {
    assertThatThrownBy(() -> new TransactionOrder(type, amount, currency))
        .isInstanceOfSatisfying(
            TransactionViolationException.class,
            e -> assertThat(e.violation()).isEqualTo(expected));
  }

  @ParameterizedTest
  @CsvSource({"99999999999999999.99", "99999999999999999.990", "9.999999999999999999E+16"})
  void acceptsTheLargestAmountThatFitsNumeric19Scale2(BigDecimal amount) {
    var order = new TransactionOrder(TransactionType.CREDIT, amount, "MXN");

    assertThat(order.amount()).isEqualTo(new BigDecimal("99999999999999999.99"));
  }

  @ParameterizedTest
  @CsvSource({
    "100000000000000000.00",
    "100000000000000000",
    "1E+17",
    "1E+30",
    "1E+999999999",
    "1E+2147483647",
    "-1E+30",
    "-1E+2147483647"
  })
  void rejectsAmountOutsideNumeric19Scale2(BigDecimal amount) {
    assertThatThrownBy(() -> new TransactionOrder(TransactionType.CREDIT, amount, "MXN"))
        .isInstanceOfSatisfying(
            TransactionViolationException.class,
            e -> assertThat(e.violation()).isEqualTo(TransactionViolation.AMOUNT_OUT_OF_RANGE));
  }

  @Test
  void rejectsNullType() {
    assertThatThrownBy(() -> new TransactionOrder(null, new BigDecimal("1500.00"), "MXN"))
        .isInstanceOf(NullPointerException.class)
        .hasMessage("type");
  }

  @Test
  void rejectsNullAmount() {
    assertThatThrownBy(() -> new TransactionOrder(TransactionType.CREDIT, null, "MXN"))
        .isInstanceOf(NullPointerException.class)
        .hasMessage("amount");
  }

  @Test
  void rejectsNullCurrency() {
    assertThatThrownBy(
            () -> new TransactionOrder(TransactionType.CREDIT, new BigDecimal("1500.00"), null))
        .isInstanceOf(NullPointerException.class)
        .hasMessage("currency");
  }
}
