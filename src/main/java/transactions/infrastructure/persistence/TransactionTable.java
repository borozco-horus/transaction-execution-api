package transactions.infrastructure.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import transactions.domain.Transaction;

final class TransactionTable {

  static final String COLUMNS =
      "id, account_id, type, amount, currency, description, status, created_at,"
          + " provider_transaction_id, balance_after, executed_at, rejection_code,"
          + " rejection_message";

  static final String PARAMETERS =
      ":id, :accountId, :type, :amount, :currency, :description, :status, :createdAt,"
          + " :providerTransactionId, :balanceAfter, :executedAt, :rejectionCode,"
          + " :rejectionMessage";

  static final String SELECT = "SELECT " + COLUMNS + " FROM transactions";

  private TransactionTable() {}

  static Optional<Transaction> findById(JdbcClient jdbc, UUID id) {
    return jdbc.sql(SELECT + " WHERE id = :id")
        .param("id", id)
        .query(TransactionRowMapper::mapRow)
        .optional();
  }

  static JdbcClient.StatementSpec bind(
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

  static OffsetDateTime toOffsetDateTime(Instant instant) {
    return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
  }
}
