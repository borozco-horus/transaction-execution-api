package transactions.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AccountIdTest {

  private static final String SUPPLEMENTARY = "😀";

  @ParameterizedTest
  @ValueSource(strings = {"", " ", " \t\n"})
  void rejectsBlankValues(String value) {
    assertViolation(value, TransactionViolation.BLANK_ACCOUNT_ID);
  }

  @Test
  void rejectsMoreThan64CodePoints() {
    assertViolation(SUPPLEMENTARY.repeat(65), TransactionViolation.ACCOUNT_ID_TOO_LONG);
  }

  @Test
  void rejectsNul() {
    assertViolation("acct\u0000-1", TransactionViolation.INVALID_ACCOUNT_ID);
  }

  @Test
  void accepts64CodePointsAndKeepsTheValueUntrimmed() {
    var sixtyFour = SUPPLEMENTARY.repeat(64);

    assertThat(new AccountId(sixtyFour).value()).isEqualTo(sixtyFour);
    assertThat(new AccountId(" acct-1 ").value()).isEqualTo(" acct-1 ");
  }

  private static void assertViolation(String value, TransactionViolation expected) {
    assertThatThrownBy(() -> new AccountId(value))
        .isInstanceOfSatisfying(
            TransactionViolationException.class,
            e -> assertThat(e.violation()).isEqualTo(expected));
  }
}
