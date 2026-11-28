package transactions.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

class TransactionOrderTest {

  @ParameterizedTest
  @CsvSource({"CREDIT, 1.00", "CREDIT, 1.000", "DEBIT, 0.99", "CREDIT, 0", "DEBIT, -5.00"})
  void rejectsAmountOfOneOrLess(TransactionType type, BigDecimal amount) {
    assertThatThrownBy(() -> new TransactionOrder(type, amount, "MXN"))
        .isInstanceOfSatisfying(
            BusinessRuleException.class,
            e -> assertThat(e.violation()).isEqualTo(BusinessRuleViolation.AMOUNT_TOO_LOW));
  }

  @ParameterizedTest
  @EnumSource(TransactionType.class)
  void acceptsAmountJustAboveOne(TransactionType type) {
    assertThatCode(() -> new TransactionOrder(type, new BigDecimal("1.01"), "MXN"))
        .doesNotThrowAnyException();
  }
}
