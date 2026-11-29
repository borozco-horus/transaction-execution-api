package transactions.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import transactions.TestcontainersConfiguration;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
class TransactionsSchemaIT {

  private static final OffsetDateTime CREATED_AT = OffsetDateTime.parse("2026-11-27T10:15:30Z");

  private final JdbcClient jdbc;

  @Autowired
  TransactionsSchemaIT(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @AfterEach
  void deleteRows() {
    jdbc.sql("DELETE FROM transactions").update();
  }

  @Test
  void storesAnExecutedRowWithExactMoneyValues() {
    var row = executedRow();
    row.put("amount", new BigDecimal("99999999999999999.99"));
    row.put("balance_after", new BigDecimal("-99999999999999999.99"));

    insert(row);

    var stored =
        jdbc.sql("SELECT amount, balance_after FROM transactions WHERE id = :id")
            .param("id", row.get("id"))
            .query((rs, n) -> new BigDecimal[] {rs.getBigDecimal(1), rs.getBigDecimal(2)})
            .single();
    assertThat(stored[0]).isEqualTo(new BigDecimal("99999999999999999.99"));
    assertThat(stored[1]).isEqualTo(new BigDecimal("-99999999999999999.99"));
  }

  @ParameterizedTest(name = "{0} = {1}")
  @CsvSource({
    "status, DONE",
    "type, credit",
    "currency, USD",
    "currency, mxn",
    "amount, 100000000000000000.00",
    "account_id, 65",
    "description, 256",
    "provider_transaction_id, 129"
  })
  void rejectsAnInvalidExecutedRow(String column, String value) {
    var row = executedRow();
    row.put(column, valueFor(column, value));

    assertThatThrownBy(() -> insert(row)).isInstanceOf(DataIntegrityViolationException.class);
  }

  @ParameterizedTest(name = "{0} = {1}")
  @CsvSource({"rejection_code, 65", "rejection_message, 513"})
  void rejectsTooLongRejectionValues(String column, String value) {
    var row = rejectedRow();
    row.put(column, valueFor(column, value));

    assertThatThrownBy(() -> insert(row)).isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void acceptsMaximumLengths() {
    var executed = executedRow();
    executed.put("account_id", "a".repeat(64));
    executed.put("description", "d".repeat(255));
    executed.put("provider_transaction_id", "p".repeat(128));
    var rejected = rejectedRow();
    rejected.put("rejection_code", "c".repeat(64));
    rejected.put("rejection_message", "m".repeat(512));

    insert(executed);
    insert(rejected);

    assertThat(jdbc.sql("SELECT count(*) FROM transactions").query(Long.class).single())
        .isEqualTo(2);
  }

  @ParameterizedTest(name = "{0} without {1}")
  @CsvSource({
    "EXECUTED, provider_transaction_id",
    "EXECUTED, balance_after",
    "EXECUTED, executed_at",
    "REJECTED, rejection_code"
  })
  void requiresTheValuesOfTheStatus(String status, String column) {
    var row = status.equals("EXECUTED") ? executedRow() : rejectedRow();
    row.put(column, null);

    assertThatThrownBy(() -> insert(row)).isInstanceOf(DataIntegrityViolationException.class);
  }

  @ParameterizedTest(name = "{0} with {1}")
  @CsvSource({
    "PENDING, provider_transaction_id",
    "UNKNOWN, balance_after",
    "FAILED, executed_at",
    "REJECTED, provider_transaction_id",
    "PENDING, rejection_code",
    "EXECUTED, rejection_message"
  })
  void forbidsValuesThatBelongToAnotherStatus(String status, String column) {
    var row =
        switch (status) {
          case "EXECUTED" -> executedRow();
          case "REJECTED" -> rejectedRow();
          default -> pendingRow();
        };
    row.put("status", status);
    row.put(column, valueFor(column, "1"));

    assertThatThrownBy(() -> insert(row)).isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void rejectsTwoRowsWithTheSameIdempotencyKey() {
    insertKeyed("key-1", hash(32));

    assertThatThrownBy(() -> insertKeyed("key-1", hash(32)))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void storesManyRowsWithoutIdempotencyKey() {
    insertKeyed(null, null);
    insertKeyed(null, null);

    assertThat(jdbc.sql("SELECT count(*) FROM transactions").query(Long.class).single())
        .isEqualTo(2);
  }

  @Test
  void limitsTheIdempotencyKeyTo64CodePoints() {
    insertKeyed("💸".repeat(64), hash(32));

    assertThatThrownBy(() -> insertKeyed("💸".repeat(65), hash(32)))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void rejectsAKeyWithoutHash() {
    assertThatThrownBy(() -> insertKeyed("key-1", null))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void rejectsAHashWithoutKey() {
    assertThatThrownBy(() -> insertKeyed(null, hash(32)))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @ParameterizedTest(name = "hash of {0} bytes")
  @ValueSource(ints = {0, 31, 33})
  void rejectsAHashThatIsNot32Bytes(int length) {
    assertThatThrownBy(() -> insertKeyed("key-1", hash(length)))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void acceptsAHashOf32Bytes() {
    insertKeyed("key-1", hash(32));

    assertThat(
            jdbc.sql("SELECT request_hash FROM transactions WHERE idempotency_key = 'key-1'")
                .query(byte[].class)
                .single())
        .isEqualTo(hash(32));
  }

  @Test
  void hasTheQueryIndexesOfSpecD11() {
    var indexes =
        jdbc.sql("SELECT indexdef FROM pg_indexes WHERE tablename = 'transactions'")
            .query(String.class)
            .list();

    assertThat(indexes)
        .contains(
            "CREATE INDEX transactions_account_created_idx ON public.transactions USING btree"
                + " (account_id, created_at DESC, id DESC)",
            "CREATE INDEX transactions_created_idx ON public.transactions USING btree"
                + " (created_at DESC, id DESC)",
            "CREATE INDEX transactions_reconciliation_idx ON public.transactions USING btree"
                + " (created_at DESC, id DESC)"
                + " WHERE ((status)::text = ANY ((ARRAY['UNKNOWN'::character varying,"
                + " 'PENDING'::character varying])::text[]))");
  }

  @Test
  void noIndexStartsWithStatusOrType() {
    var leadingColumns =
        jdbc.sql(
                """
                SELECT a.attname
                FROM pg_index i
                JOIN pg_class t ON t.oid = i.indrelid
                JOIN pg_attribute a ON a.attrelid = t.oid AND a.attnum = i.indkey[0]
                WHERE t.relname = 'transactions'
                """)
            .query(String.class)
            .list();

    assertThat(leadingColumns).isNotEmpty().doesNotContain("status", "type");
  }

  private void insert(Map<String, Object> row) {
    jdbc.sql(
            """
            INSERT INTO transactions (id, account_id, type, amount, currency, description, status,
                created_at, provider_transaction_id, balance_after, executed_at, rejection_code,
                rejection_message)
            VALUES (:id, :account_id, :type, :amount, :currency, :description, :status,
                :created_at, :provider_transaction_id, :balance_after, :executed_at,
                :rejection_code, :rejection_message)
            """)
        .params(row)
        .update();
  }

  private void insertKeyed(String key, byte[] hash) {
    var row = pendingRow();
    jdbc.sql(
            """
            INSERT INTO transactions (id, account_id, type, amount, currency, status, created_at,
                idempotency_key, request_hash)
            VALUES (:id, :account_id, :type, :amount, :currency, :status, :created_at,
                :key, :hash)
            """)
        .params(row)
        .param("key", key)
        .param("hash", hash)
        .update();
  }

  private static byte[] hash(int length) {
    var bytes = new byte[length];
    Arrays.fill(bytes, (byte) 7);
    return bytes;
  }

  private static Map<String, Object> pendingRow() {
    var row = new HashMap<String, Object>();
    row.put("id", UUID.randomUUID());
    row.put("account_id", "account-1");
    row.put("type", "CREDIT");
    row.put("amount", new BigDecimal("1500.00"));
    row.put("currency", "MXN");
    row.put("description", null);
    row.put("status", "PENDING");
    row.put("created_at", CREATED_AT);
    row.put("provider_transaction_id", null);
    row.put("balance_after", null);
    row.put("executed_at", null);
    row.put("rejection_code", null);
    row.put("rejection_message", null);
    return row;
  }

  private static Map<String, Object> executedRow() {
    var row = pendingRow();
    row.put("status", "EXECUTED");
    row.put("provider_transaction_id", "provider-tx-1");
    row.put("balance_after", new BigDecimal("2500.00"));
    row.put("executed_at", CREATED_AT.plusSeconds(1));
    return row;
  }

  private static Map<String, Object> rejectedRow() {
    var row = pendingRow();
    row.put("status", "REJECTED");
    row.put("rejection_code", "INSUFFICIENT_FUNDS");
    row.put("rejection_message", "Not enough funds");
    return row;
  }

  private static Object valueFor(String column, String value) {
    return switch (column) {
      case "amount", "balance_after" -> new BigDecimal(value);
      case "executed_at" -> CREATED_AT;
      case "account_id",
          "description",
          "provider_transaction_id",
          "rejection_code",
          "rejection_message" ->
          value.chars().allMatch(Character::isDigit) ? "x".repeat(Integer.parseInt(value)) : value;
      default -> value;
    };
  }
}
