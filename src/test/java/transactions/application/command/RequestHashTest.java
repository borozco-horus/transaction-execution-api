package transactions.application.command;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import transactions.domain.TransactionOrder;
import transactions.domain.TransactionType;

class RequestHashTest {

  // Known answers computed outside Java: each field as a 4-byte big-endian length plus its UTF-8
  // bytes (null as ffffffff), built with printf and hashed with sha256sum (spec A9).
  private static final String PAYROLL_VECTOR =
      "24249b03a1ebc72df0c044d641002b78e068fc21a5658de7f3ed50418726dcfc";
  private static final String NULL_DESCRIPTION_VECTOR =
      "41c04850963bf7e7ba56563dd797f05e4be3abe21acf49a5fde3ecff9c011faa";
  private static final String NON_ASCII_VECTOR =
      "cb6c8a0c6ea2a47f0d85d676b0d6edc6032005b6191b8597c50bd33b37c9c1fe";

  @Test
  void matchesTheKnownAnswerForADescribedCredit() {
    var hash = RequestHash.of("account-1", order(TransactionType.CREDIT, "1500.00"), "Payroll");

    assertThat(hex(hash)).isEqualTo(PAYROLL_VECTOR);
  }

  @Test
  void matchesTheKnownAnswerForANullDescription() {
    var hash = RequestHash.of("account-1", order(TransactionType.CREDIT, "1500.00"), null);

    assertThat(hex(hash)).isEqualTo(NULL_DESCRIPTION_VECTOR);
  }

  @Test
  void usesTheUtf8ByteLengthOfNonAsciiFields() {
    var hash = RequestHash.of("💸", order(TransactionType.DEBIT, "10.00"), "");

    assertThat(hex(hash)).isEqualTo(NON_ASCII_VECTOR);
  }

  @Test
  void numericallyEqualAmountsGiveTheSameHash() {
    var expected = RequestHash.of("account-1", order(TransactionType.CREDIT, "1500.00"), "Payroll");

    assertThat(RequestHash.of("account-1", order(TransactionType.CREDIT, "1500"), "Payroll"))
        .isEqualTo(expected);
    assertThat(RequestHash.of("account-1", order(TransactionType.CREDIT, "1.5E+3"), "Payroll"))
        .isEqualTo(expected);
  }

  @Test
  void anAbsentDescriptionDiffersFromAnEmptyOne() {
    var order = order(TransactionType.CREDIT, "1500.00");

    assertThat(RequestHash.of("account-1", order, null))
        .isNotEqualTo(RequestHash.of("account-1", order, ""));
  }

  @Test
  void changingAnySingleFieldChangesTheHash() {
    var base = RequestHash.of("account-1", order(TransactionType.CREDIT, "1500.00"), "Payroll");

    assertThat(RequestHash.of("account-2", order(TransactionType.CREDIT, "1500.00"), "Payroll"))
        .isNotEqualTo(base);
    assertThat(RequestHash.of("account-1", order(TransactionType.DEBIT, "1500.00"), "Payroll"))
        .isNotEqualTo(base);
    assertThat(RequestHash.of("account-1", order(TransactionType.CREDIT, "1500.01"), "Payroll"))
        .isNotEqualTo(base);
    assertThat(RequestHash.of("account-1", order(TransactionType.CREDIT, "1500.00"), "Payrol"))
        .isNotEqualTo(base);
  }

  private static TransactionOrder order(TransactionType type, String amount) {
    return new TransactionOrder(type, new BigDecimal(amount), "MXN");
  }

  private static String hex(byte[] hash) {
    return HexFormat.of().formatHex(hash);
  }
}
