package transactions.infrastructure.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import transactions.application.command.KeyedTransaction;
import transactions.application.command.TransactionCommandRepository;
import transactions.application.query.TransactionFilter;
import transactions.application.query.TransactionQueryRepository;
import transactions.domain.Transaction;
import transactions.domain.TransactionStatus;
import transactions.domain.TransactionType;

@Repository
public class JdbcTransactionRepository
    implements TransactionCommandRepository, TransactionQueryRepository {

  private final JdbcClient jdbc;

  public JdbcTransactionRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public void insert(Transaction transaction) {
    bindTransaction(
            jdbc.sql(
                """
                INSERT INTO transactions (
                  id, account_id, type, amount, currency, description, status, created_at,
                  provider_transaction_id, balance_after, executed_at, rejection_code,
                  rejection_message)
                VALUES (
                  :id, :accountId, :type, :amount, :currency, :description, :status, :createdAt,
                  :providerTransactionId, :balanceAfter, :executedAt, :rejectionCode,
                  :rejectionMessage)
                """),
            transaction)
        .update();
  }

  @Override
  public boolean insertIfKeyAbsent(Transaction pending, String idempotencyKey, byte[] requestHash) {
    var rows =
        bindTransaction(
                jdbc.sql(
                    """
                    INSERT INTO transactions (
                      id, account_id, type, amount, currency, description, status, created_at,
                      provider_transaction_id, balance_after, executed_at, rejection_code,
                      rejection_message, idempotency_key, request_hash)
                    VALUES (
                      :id, :accountId, :type, :amount, :currency, :description, :status,
                      :createdAt, :providerTransactionId, :balanceAfter, :executedAt,
                      :rejectionCode, :rejectionMessage, :idempotencyKey, :requestHash)
                    ON CONFLICT (idempotency_key) DO NOTHING
                    """),
                pending)
            .param("idempotencyKey", idempotencyKey)
            .param("requestHash", requestHash)
            .update();
    return rows == 1;
  }

  @Override
  public Optional<KeyedTransaction> findByIdempotencyKey(String idempotencyKey) {
    return jdbc.sql(
            """
            SELECT id, account_id, type, amount, currency, description, status, created_at,
              provider_transaction_id, balance_after, executed_at, rejection_code,
              rejection_message, request_hash
            FROM transactions
            WHERE idempotency_key = :idempotencyKey
            """)
        .param("idempotencyKey", idempotencyKey)
        .query(
            (rs, rowNum) -> new KeyedTransaction(mapRow(rs, rowNum), rs.getBytes("request_hash")))
        .optional();
  }

  @Override
  public boolean updateIfPending(Transaction completed) {
    var rows =
        jdbc.sql(
                """
                UPDATE transactions
                SET status = :status,
                  provider_transaction_id = :providerTransactionId,
                  balance_after = :balanceAfter,
                  executed_at = :executedAt,
                  rejection_code = :rejectionCode,
                  rejection_message = :rejectionMessage
                WHERE id = :id AND status = 'PENDING'
                """)
            .param("id", completed.id())
            .param("status", completed.status().name())
            .param("providerTransactionId", completed.providerTransactionId())
            .param("balanceAfter", completed.balanceAfter())
            .param("executedAt", toOffsetDateTime(completed.executedAt()))
            .param("rejectionCode", completed.rejectionCode())
            .param("rejectionMessage", completed.rejectionMessage())
            .update();
    return rows == 1;
  }

  @Override
  public boolean markPendingIfFailed(UUID id) {
    var rows =
        jdbc.sql("UPDATE transactions SET status = 'PENDING' WHERE id = :id AND status = 'FAILED'")
            .param("id", id)
            .update();
    return rows == 1;
  }

  @Override
  public Optional<Transaction> findById(UUID id) {
    return jdbc.sql(
            """
            SELECT id, account_id, type, amount, currency, description, status, created_at,
              provider_transaction_id, balance_after, executed_at, rejection_code, rejection_message
            FROM transactions
            WHERE id = :id
            """)
        .param("id", id)
        .query(JdbcTransactionRepository::mapRow)
        .optional();
  }

  @Override
  public List<Transaction> findPage(TransactionFilter filter, long offset, int limit) {
    var predicates = new ArrayList<String>();
    if (filter.accountId() != null) {
      predicates.add("account_id = :accountId");
    }
    if (filter.status() != null) {
      predicates.add("status = :status");
    }
    if (filter.type() != null) {
      predicates.add("type = :type");
    }
    var where = predicates.isEmpty() ? "" : "WHERE " + String.join(" AND ", predicates) + " ";
    var statement =
        jdbc.sql(
            """
            SELECT id, account_id, type, amount, currency, description, status, created_at,
              provider_transaction_id, balance_after, executed_at, rejection_code, rejection_message
            FROM transactions \
            """
                + where
                + """
                ORDER BY created_at DESC, id DESC
                LIMIT :limit OFFSET :offset
                """);
    if (filter.accountId() != null) {
      statement = statement.param("accountId", filter.accountId());
    }
    if (filter.status() != null) {
      statement = statement.param("status", filter.status().name());
    }
    if (filter.type() != null) {
      statement = statement.param("type", filter.type().name());
    }
    return statement
        .param("limit", limit)
        .param("offset", offset)
        .query(JdbcTransactionRepository::mapRow)
        .list();
  }

  private static JdbcClient.StatementSpec bindTransaction(
      JdbcClient.StatementSpec statement, Transaction transaction) {
    return statement
        .param("id", transaction.id())
        .param("accountId", transaction.accountId())
        .param("type", transaction.type().name())
        .param("amount", transaction.amount())
        .param("currency", transaction.currency())
        .param("description", transaction.description())
        .param("status", transaction.status().name())
        .param("createdAt", toOffsetDateTime(transaction.createdAt()))
        .param("providerTransactionId", transaction.providerTransactionId())
        .param("balanceAfter", transaction.balanceAfter())
        .param("executedAt", toOffsetDateTime(transaction.executedAt()))
        .param("rejectionCode", transaction.rejectionCode())
        .param("rejectionMessage", transaction.rejectionMessage());
  }

  private static Transaction mapRow(ResultSet rs, int rowNum) throws SQLException {
    return new Transaction(
        rs.getObject("id", UUID.class),
        rs.getString("account_id"),
        TransactionType.valueOf(rs.getString("type")),
        rs.getBigDecimal("amount"),
        rs.getString("currency"),
        rs.getString("description"),
        TransactionStatus.valueOf(rs.getString("status")),
        toInstant(rs.getObject("created_at", OffsetDateTime.class)),
        rs.getString("provider_transaction_id"),
        rs.getBigDecimal("balance_after"),
        toInstant(rs.getObject("executed_at", OffsetDateTime.class)),
        rs.getString("rejection_code"),
        rs.getString("rejection_message"));
  }

  private static OffsetDateTime toOffsetDateTime(Instant instant) {
    return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
  }

  private static Instant toInstant(OffsetDateTime value) {
    return value == null ? null : value.toInstant();
  }
}
