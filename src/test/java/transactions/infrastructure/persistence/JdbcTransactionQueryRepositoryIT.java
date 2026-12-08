package transactions.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import transactions.TestcontainersConfiguration;
import transactions.application.query.TransactionFilter;
import transactions.domain.AccountId;
import transactions.domain.Transaction;
import transactions.domain.TransactionOrder;
import transactions.domain.TransactionStatus;
import transactions.domain.TransactionType;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
class JdbcTransactionQueryRepositoryIT {

  private static final Instant CREATED_AT = Instant.parse("2026-11-27T10:15:30.123456Z");
  private static final Instant EXECUTED_AT = Instant.parse("2026-11-27T10:15:31.654321Z");

  private static final TransactionFilter NO_FILTER = new TransactionFilter(null, null, null);

  private final JdbcTransactionQueryRepository repository;
  private final JdbcTransactionCommandRepository commands;
  private final JdbcClient jdbc;

  @Autowired
  JdbcTransactionQueryRepositoryIT(
      JdbcTransactionQueryRepository repository,
      JdbcTransactionCommandRepository commands,
      JdbcClient jdbc) {
    this.repository = repository;
    this.commands = commands;
    this.jdbc = jdbc;
  }

  @AfterEach
  void deleteRows() {
    jdbc.sql("DELETE FROM transactions").update();
  }

  @Test
  void readsBackAnExecutedTransactionWithEveryField() {
    var executed =
        pending(TransactionType.DEBIT, "250.50", "Rent")
            .executed("provider-tx-1", new BigDecimal("-0.01"), EXECUTED_AT);
    commands.insert(executed);

    var found = repository.findById(executed.id());

    assertThat(found).contains(executed);
    assertThat(found.orElseThrow().amount()).hasScaleOf(2);
  }

  @Test
  void readsBackARejectedTransactionWithEveryField() {
    var rejected =
        pending(TransactionType.DEBIT, "9999.99", "Card")
            .rejected("INSUFFICIENT_FUNDS", "Balance too low");
    commands.insert(rejected);

    assertThat(repository.findById(rejected.id())).contains(rejected);
  }

  @Test
  void findsNothingForAnUnknownId() {
    assertThat(repository.findById(UUID.randomUUID())).isEmpty();
  }

  @Test
  void findReturnsRowsNewestFirst() {
    var oldest = insertAt(uuid(1), "2026-11-27T10:00:00Z");
    var newest = insertAt(uuid(2), "2026-11-27T12:00:00Z");
    var middle = insertAt(uuid(3), "2026-11-27T11:00:00Z");

    assertThat(repository.findPage(NO_FILTER, 0, 10)).containsExactly(newest, middle, oldest);
  }

  @Test
  void findBreaksCreatedAtTiesByIdDescending() {
    var first = insertAt(uuid(1), "2026-11-27T10:00:00Z");
    var third = insertAt(uuid(3), "2026-11-27T10:00:00Z");
    var second = insertAt(uuid(2), "2026-11-27T10:00:00Z");

    assertThat(repository.findPage(NO_FILTER, 0, 10)).containsExactly(third, second, first);
  }

  @Test
  void findSkipsTheOffsetAndCapsAtTheLimit() {
    var rows = new ArrayList<Transaction>();
    for (int i = 1; i <= 5; i++) {
      rows.add(insertAt(uuid(i), "2026-11-27T10:00:00Z"));
    }
    // Order is id descending: rows 5, 4, 3, 2, 1.

    assertThat(repository.findPage(NO_FILTER, 1, 2)).containsExactly(rows.get(3), rows.get(2));
  }

  @Test
  void findAcceptsAnOffsetBeyondTheIntegerRange() {
    insertAt(uuid(1), "2026-11-27T10:00:00Z");

    assertThat(repository.findPage(NO_FILTER, 2_147_483_647L * 100, 100)).isEmpty();
  }

  @Test
  void findFiltersByAccountId() {
    var rows = insertMixedRows();

    assertThat(repository.findPage(new TransactionFilter("account-A", null, null), 0, 10))
        .containsExactly(rows.get(5), rows.get(2), rows.get(1), rows.get(0));
  }

  @Test
  void findFiltersByStatus() {
    var rows = insertMixedRows();

    assertThat(
            repository.findPage(
                new TransactionFilter(null, TransactionStatus.PENDING, null), 0, 10))
        .containsExactly(rows.get(3), rows.get(2), rows.get(0));
  }

  @Test
  void findFiltersByType() {
    var rows = insertMixedRows();

    assertThat(
            repository.findPage(new TransactionFilter(null, null, TransactionType.CREDIT), 0, 10))
        .containsExactly(rows.get(3), rows.get(1), rows.get(0));
  }

  @Test
  void findRequiresEveryGivenFilterToMatch() {
    var rows = insertMixedRows();
    var filter =
        new TransactionFilter("account-A", TransactionStatus.PENDING, TransactionType.CREDIT);

    assertThat(repository.findPage(filter, 0, 10)).containsExactly(rows.get(0));
  }

  @Test
  void findKeepsTheOrderWhenFiltering() {
    var rows = insertMixedRows();
    var filter = new TransactionFilter("account-A", TransactionStatus.UNKNOWN, null);

    assertThat(repository.findPage(filter, 0, 10)).containsExactly(rows.get(5), rows.get(1));
  }

  // Index 0 to 5 are created one hour apart, oldest first.
  private List<Transaction> insertMixedRows() {
    return List.of(
        insertRow("account-A", TransactionType.CREDIT, false, "2026-11-27T10:00:00Z"),
        insertRow("account-A", TransactionType.CREDIT, true, "2026-11-27T11:00:00Z"),
        insertRow("account-A", TransactionType.DEBIT, false, "2026-11-27T12:00:00Z"),
        insertRow("account-B", TransactionType.CREDIT, false, "2026-11-27T13:00:00Z"),
        insertRow("account-B", TransactionType.DEBIT, true, "2026-11-27T14:00:00Z"),
        insertRow("account-A", TransactionType.DEBIT, true, "2026-11-27T15:00:00Z"));
  }

  private Transaction insertRow(
      String accountId, TransactionType type, boolean unknown, String createdAt) {
    var pending =
        Transaction.pending(
            UUID.randomUUID(),
            new AccountId(accountId),
            new TransactionOrder(type, new BigDecimal("10.00"), "MXN"),
            null,
            Instant.parse(createdAt));
    var row = unknown ? pending.unknown() : pending;
    commands.insert(row);
    return row;
  }

  private Transaction insertAt(UUID id, String createdAt) {
    var row =
        Transaction.pending(
            id,
            new AccountId("account-1"),
            new TransactionOrder(TransactionType.CREDIT, new BigDecimal("10.00"), "MXN"),
            null,
            Instant.parse(createdAt));
    commands.insert(row);
    return row;
  }

  private static UUID uuid(int n) {
    return new UUID(0L, n);
  }

  private static Transaction pending(TransactionType type, String amount, String description) {
    return Transaction.pending(
        UUID.randomUUID(),
        new AccountId("account-1"),
        new TransactionOrder(type, new BigDecimal(amount), "MXN"),
        description,
        CREATED_AT);
  }
}
