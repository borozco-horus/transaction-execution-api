package transactions.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import transactions.domain.Transaction;
import transactions.domain.TransactionStatus;
import transactions.domain.TransactionType;
import transactions.domain.TransactionViolationException;

class ExecuteTransactionTest {

  private static final Instant NOW = Instant.parse("2026-11-27T10:15:30.123456Z");

  private final InMemoryTransactionRepository repository = new InMemoryTransactionRepository();
  private final RecordingTransactionProvider provider =
      new RecordingTransactionProvider(repository);
  private final ExecuteTransaction executeTransaction =
      new ExecuteTransaction(repository, provider, Clock.fixed(NOW, ZoneOffset.UTC));

  @ParameterizedTest
  @CsvSource({
    "CREDIT, 1.00, MXN",
    "DEBIT, 10000.01, MXN",
    "CREDIT, 1500.00, USD",
    "CREDIT, 10.001, MXN"
  })
  void invalidOrderStoresNothingAndDoesNotCallTheProvider(
      TransactionType type, BigDecimal amount, String currency) {
    assertThatThrownBy(() -> executeTransaction.execute("account-1", type, amount, currency, null))
        .isInstanceOf(TransactionViolationException.class);

    assertThat(provider.requests()).isEmpty();
    assertThat(repository.rows()).isEmpty();
  }

  @Test
  void storesPendingTransactionBeforeCallingTheProviderOnce() {
    executeTransaction.execute(
        "account-1", TransactionType.CREDIT, new BigDecimal("1500"), "MXN", "salary");

    assertThat(provider.requests()).hasSize(1);
    Transaction sent = provider.requests().getFirst();
    assertThat(sent.status()).isEqualTo(TransactionStatus.PENDING);
    assertThat(sent.accountId()).isEqualTo("account-1");
    assertThat(sent.type()).isEqualTo(TransactionType.CREDIT);
    assertThat(sent.amount()).isEqualTo(new BigDecimal("1500.00"));
    assertThat(sent.currency()).isEqualTo("MXN");
    assertThat(sent.description()).isEqualTo("salary");
    assertThat(sent.createdAt()).isEqualTo(NOW);
    assertThat(provider.rowsStoredAtCallTime()).containsExactly(sent);
  }
}
