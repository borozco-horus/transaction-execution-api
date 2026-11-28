package transactions.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

class TransactionStatusTest {

  private static final TransactionStatus[] FINAL_STATUSES = {
    TransactionStatus.EXECUTED,
    TransactionStatus.REJECTED,
    TransactionStatus.UNKNOWN,
    TransactionStatus.FAILED
  };

  @ParameterizedTest
  @EnumSource(names = {"EXECUTED", "REJECTED", "UNKNOWN", "FAILED"})
  void pendingMovesToEachFinalStatus(TransactionStatus next) {
    assertThat(TransactionStatus.PENDING.canTransitionTo(next)).isTrue();
  }

  @ParameterizedTest
  @MethodSource("forbiddenTransitions")
  void noOtherTransitionIsAllowed(TransactionStatus from, TransactionStatus to) {
    assertThat(from.canTransitionTo(to)).isFalse();
  }

  static Stream<Arguments> forbiddenTransitions() {
    Stream<Arguments> fromFinal =
        Arrays.stream(FINAL_STATUSES)
            .flatMap(from ->
                Arrays.stream(TransactionStatus.values()).map(to -> Arguments.of(from, to)));
    return Stream.concat(
        Stream.of(Arguments.of(TransactionStatus.PENDING, TransactionStatus.PENDING)), fromFinal);
  }
}
