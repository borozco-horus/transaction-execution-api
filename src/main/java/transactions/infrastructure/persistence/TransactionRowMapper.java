package transactions.infrastructure.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import transactions.domain.Transaction;
import transactions.domain.TransactionStatus;
import transactions.domain.TransactionType;

/** The column list and the row mapping shared by the command and query adapters. */
final class TransactionRowMapper {

  static final String COLUMNS =
      """
      id, account_id, type, amount, currency, description, status, created_at,
        provider_transaction_id, balance_after, executed_at, rejection_code, rejection_message\
      """;

  private TransactionRowMapper() {}

  static Transaction mapRow(ResultSet rs, int rowNum) throws SQLException {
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

  static OffsetDateTime toOffsetDateTime(Instant instant) {
    return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
  }

  private static Instant toInstant(OffsetDateTime value) {
    return value == null ? null : value.toInstant();
  }
}
