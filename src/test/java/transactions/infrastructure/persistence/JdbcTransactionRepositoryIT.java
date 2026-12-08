package transactions.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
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
class JdbcTransactionRepositoryIT {

  private static final Instant CREATED_AT = Instant.parse("2026-11-27T10:15:30.123456Z");
  private static final Instant EXECUTED_AT = Instant.parse("2026-11-27T10:15:31.654321Z");

  private static final TransactionFilter NO_FILTER = new TransactionFilter(null, null, null);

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

  @Test
  void insertsAKeyedRowAndFindsItByKeyWithItsHash() {
    var pending = pending(TransactionType.CREDIT, "1500.00", "Payroll");
    var hash = hash(1);

    var inserted = repository.insertIfKeyAbsent(pending, "key-1", hash);

    assertThat(inserted).isTrue();
    var found = repository.findByIdempotencyKey("key-1").orElseThrow();
    assertThat(found.transaction()).isEqualTo(pending);
    assertThat(found.requestHash()).hasSize(32).containsExactly(hash);
  }

  @Test
  void keepsTheOriginalRowWhenTheKeyIsAlreadyTaken() {
    var original = pending(TransactionType.CREDIT, "1500.00", "Payroll");
    var other = pending(TransactionType.DEBIT, "20.00", "Other");
    repository.insertIfKeyAbsent(original, "key-1", hash(1));

    var inserted = repository.insertIfKeyAbsent(other, "key-1", hash(2));

    assertThat(inserted).isFalse();
    assertThat(jdbc.sql("SELECT count(*) FROM transactions").query(Long.class).single())
        .isEqualTo(1);
    var found = repository.findByIdempotencyKey("key-1").orElseThrow();
    assertThat(found.transaction()).isEqualTo(original);
    assertThat(found.requestHash()).containsExactly(hash(1));
    assertThat(repository.findById(other.id())).isEmpty();
  }

  @Test
  void failsWhenAKeyedInsertDuplicatesAnExistingId() {
    var existing = pending(TransactionType.CREDIT, "1500.00", "Payroll");
    repository.insertIfKeyAbsent(existing, "key-1", hash(1));

    assertThatThrownBy(() -> repository.insertIfKeyAbsent(existing, "key-2", hash(2)))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void findsNothingForAnUnknownKeyOrForAKeylessRow() {
    repository.insert(pending(TransactionType.CREDIT, "1500.00", "Payroll"));

    assertThat(repository.findByIdempotencyKey("unknown")).isEmpty();
    assertThat(repository.findByIdempotencyKey("")).isEmpty();
  }

  @Test
  void matchesTheKeyExactly() {
    repository.insertIfKeyAbsent(
        pending(TransactionType.CREDIT, "1500.00", null), "key-1", hash(1));

    assertThat(repository.findByIdempotencyKey("Key-1")).isEmpty();
    assertThat(repository.findByIdempotencyKey("key-%")).isEmpty();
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

  @Test
  void putsAFailedRowBackToPendingAndTouchesNoOtherRow() {
    var failed = pending(TransactionType.DEBIT, "250.50", "Rent").failed();
    var otherFailed = pending(TransactionType.CREDIT, "1500.00", "Payroll").failed();
    repository.insert(failed);
    repository.insert(otherFailed);

    var changed = repository.markPendingIfFailed(failed.id());

    assertThat(changed).isTrue();
    assertThat(repository.findById(failed.id())).contains(failed.pendingAgain());
    assertThat(repository.findById(otherFailed.id())).contains(otherFailed);
  }

  @Test
  void aSecondMarkingOfTheSameRowChangesNothing() {
    var failed = pending(TransactionType.DEBIT, "250.50", "Rent").failed();
    repository.insert(failed);
    repository.markPendingIfFailed(failed.id());

    assertThat(repository.markPendingIfFailed(failed.id())).isFalse();
  }

  @ParameterizedTest
  @MethodSource("rowsThatAreNotFailed")
  void leavesARowThatIsNotFailed(Function<Transaction, Transaction> status) {
    var row = status.apply(pending(TransactionType.DEBIT, "250.50", "Rent"));
    repository.insert(row);

    var changed = repository.markPendingIfFailed(row.id());

    assertThat(changed).isFalse();
    assertThat(repository.findById(row.id())).contains(row);
  }

  static Stream<Function<Transaction, Transaction>> rowsThatAreNotFailed() {
    return Stream.of(
        pending -> pending,
        pending -> pending.executed("provider-tx-1", new BigDecimal("749.50"), EXECUTED_AT),
        pending -> pending.rejected("INSUFFICIENT_FUNDS", "Balance too low"),
        Transaction::unknown);
  }

  @Test
  void markingAnUnknownIdChangesNothing() {
    assertThat(repository.markPendingIfFailed(UUID.randomUUID())).isFalse();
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
    repository.insert(row);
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
    repository.insert(row);
    return row;
  }

  private static UUID uuid(int n) {
    return new UUID(0L, n);
  }

  private static byte[] hash(int seed) {
    var bytes = new byte[32];
    Arrays.fill(bytes, (byte) seed);
    return bytes;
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
