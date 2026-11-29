package transactions.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class TransactionTest {

  private static final Instant NOW = Instant.parse("2026-11-27T10:15:30Z");

  @ParameterizedTest(name = "{0}")
  @MethodSource("completions")
  void aCompletedTransactionCannotBeCompletedAgain(
      String completion, UnaryOperator<Transaction> complete) {
    Transaction completed = complete.apply(pending());

    assertThatThrownBy(() -> complete.apply(completed)).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void aFailedTransactionGoesBackToPendingKeepingItsIdentityAndOrder() {
    var failed = pending().failed();

    var again = failed.pendingAgain();

    assertThat(again).isEqualTo(pending(failed.id()));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("completions")
  void onlyAFailedTransactionCanGoBackToPending(
      String completion, UnaryOperator<Transaction> complete) {
    var completed = complete.apply(pending());

    if (completed.status() != TransactionStatus.FAILED) {
      assertThatThrownBy(completed::pendingAgain).isInstanceOf(IllegalStateException.class);
    }
  }

  static Stream<Arguments> completions() {
    return Stream.of(
        Arguments.of(
            "executed",
            (UnaryOperator<Transaction>)
                t -> t.executed("provider-tx-1", new BigDecimal("2500.00"), NOW)),
        Arguments.of("rejected", (UnaryOperator<Transaction>) t -> t.rejected("CODE", "message")),
        Arguments.of("unknown", (UnaryOperator<Transaction>) Transaction::unknown),
        Arguments.of("failed", (UnaryOperator<Transaction>) Transaction::failed));
  }

  private static Transaction pending() {
    return pending(UUID.randomUUID());
  }

  private static Transaction pending(UUID id) {
    return Transaction.pending(
        id,
        new AccountId("account-1"),
        new TransactionOrder(TransactionType.CREDIT, new BigDecimal("1500.00"), "MXN"),
        null,
        NOW);
  }
}
