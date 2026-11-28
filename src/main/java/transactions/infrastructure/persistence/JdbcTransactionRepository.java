package transactions.infrastructure.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import transactions.application.TransactionRepository;
import transactions.domain.Transaction;
import transactions.domain.TransactionStatus;
import transactions.domain.TransactionType;

@Repository
public class JdbcTransactionRepository implements TransactionRepository {

  private final JdbcClient jdbc;

  public JdbcTransactionRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public void insert(Transaction transaction) {
    jdbc.sql(
            """
            INSERT INTO transactions (
              id, account_id, type, amount, currency, description, status, created_at,
              provider_transaction_id, balance_after, executed_at, rejection_code, rejection_message)
            VALUES (
              :id, :accountId, :type, :amount, :currency, :description, :status, :createdAt,
              :providerTransactionId, :balanceAfter, :executedAt, :rejectionCode, :rejectionMessage)
            """)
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
        .param("rejectionMessage", transaction.rejectionMessage())
        .update();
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
