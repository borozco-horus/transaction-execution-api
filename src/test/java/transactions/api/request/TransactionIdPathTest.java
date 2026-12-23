package transactions.api.request;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import transactions.api.error.InvalidRequestException;

class TransactionIdPathTest {

  @Test
  void parsesALowercaseCanonicalUuid() {
    assertThat(TransactionIdPath.parse("0f939026-e295-4f2b-8636-1ad826d25db2"))
        .isEqualTo(new UUID(0x0f939026e2954f2bL, 0x86361ad826d25db2L));
  }

  @Test
  void parsesAnUppercaseCanonicalUuidAsTheSameId() {
    assertThat(TransactionIdPath.parse("0F939026-E295-4F2B-8636-1AD826D25DB2"))
        .isEqualTo(TransactionIdPath.parse("0f939026-e295-4f2b-8636-1ad826d25db2"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "1-1-1-1-1",
        "not-a-uuid",
        "0f939026e2954f2b86361ad826d25db2",
        "{0f939026-e295-4f2b-8636-1ad826d25db2}",
        "0f939026-e295-4f2b-8636-1ad826d25db2a",
        "0f939026-e295-4f2b-8636-1ad826d25db",
        "0g939026-e295-4f2b-8636-1ad826d25db2",
        " 0f939026-e295-4f2b-8636-1ad826d25db2"
      })
  void rejectsAnythingButEightFourFourFourTwelveHexDigits(String id) {
    assertThatThrownBy(() -> TransactionIdPath.parse(id))
        .isInstanceOfSatisfying(
            InvalidRequestException.class,
            e -> {
              assertThat(e.code()).isEqualTo("INVALID_TRANSACTION_ID");
              assertThat(e.field()).isNull();
            });
  }
}
