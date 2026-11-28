package transactions.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import transactions.TestcontainersConfiguration;
import transactions.domain.Transaction;
import transactions.domain.TransactionOrder;
import transactions.domain.TransactionType;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
class JdbcTransactionRepositoryIT {

  private static final Instant CREATED_AT = Instant.parse("2026-11-27T10:15:30.123456Z");
  private static final Instant EXECUTED_AT = Instant.parse("2026-11-27T10:15:31.654321Z");

  private final JdbcTransactionRepository repository;
  private final JdbcClient jdbc;

  @Autowired
  JdbcTransactionRepositoryIT(JdbcTransactionRepository repository, JdbcClient jdbc) {
    this.repository = repository;
    this.jdbc = jdbc;
  }

  @AfterEach
  void deleteRows() {
    jdbc.sql("DELETE FROM transactions").update();
  }

  @Test
  void readsBackAPendingTransactionWithEveryField() {
    var pending = pending(TransactionType.CREDIT, "1500.00", "Payroll");

    repository.insert(pending);

    var found = repository.findById(pending.id());
    assertThat(found).contains(pending);
    assertThat(found.orElseThrow().amount()).hasScaleOf(2);
  }

  @Test
  void readsBackAPendingTransactionWithoutDescription() {
    var pending = pending(TransactionType.DEBIT, "10000.00", null);

    repository.insert(pending);

    assertThat(repository.findById(pending.id())).contains(pending);
  }

  @Test
  void readsBackAnExecutedTransactionWithEveryField() {
    var executed =
        pending(TransactionType.DEBIT, "250.50", "Rent")
            .executed("provider-tx-1", new BigDecimal("-0.01"), EXECUTED_AT);

    repository.insert(executed);

    assertThat(repository.findById(executed.id())).contains(executed);
  }

  @Test
  void readsBackARejectedTransactionWithEveryField() {
    var rejected =
        pending(TransactionType.DEBIT, "9999.99", "Card")
            .rejected("INSUFFICIENT_FUNDS", "Balance too low");

    repository.insert(rejected);

    assertThat(repository.findById(rejected.id())).contains(rejected);
  }

  @Test
  void findsNothingForAnUnknownId() {
    assertThat(repository.findById(UUID.randomUUID())).isEmpty();
  }

  @Test
  void completesARowThatIsStillPending() {
    var pending = pending(TransactionType.DEBIT, "250.50", "Rent");
    var other = pending(TransactionType.CREDIT, "1500.00", "Payroll");
    repository.insert(pending);
    repository.insert(other);
    var executed = pending.executed("provider-tx-1", new BigDecimal("749.50"), EXECUTED_AT);

    var updated = repository.updateIfPending(executed);

    assertThat(updated).isTrue();
    assertThat(repository.findById(pending.id())).contains(executed);
    assertThat(repository.findById(other.id())).contains(other);
  }

  @Test
  void leavesARowThatIsAlreadyFinal() {
    var pending = pending(TransactionType.DEBIT, "250.50", "Rent");
    var rejected = pending.rejected("INSUFFICIENT_FUNDS", "Balance too low");
    repository.insert(rejected);

    var updated =
        repository.updateIfPending(
            pending.executed("provider-tx-1", new BigDecimal("749.50"), EXECUTED_AT));

    assertThat(updated).isFalse();
    assertThat(repository.findById(pending.id())).contains(rejected);
  }

  @Test
  void updatesNothingForAnUnknownId() {
    var executed =
        pending(TransactionType.DEBIT, "250.50", "Rent")
            .executed("provider-tx-1", new BigDecimal("749.50"), EXECUTED_AT);

    var updated = repository.updateIfPending(executed);

    assertThat(updated).isFalse();
    assertThat(jdbc.sql("SELECT count(*) FROM transactions").query(Long.class).single()).isZero();
  }

  private static Transaction pending(TransactionType type, String amount, String description) {
    return Transaction.pending(
        UUID.randomUUID(),
        "account-1",
        new TransactionOrder(type, new BigDecimal(amount), "MXN"),
        description,
        CREATED_AT);
  }
}
