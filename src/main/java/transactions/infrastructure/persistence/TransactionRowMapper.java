package transactions.infrastructure.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;
import transactions.domain.Transaction;
import transactions.domain.TransactionStatus;
import transactions.domain.TransactionType;

final class TransactionRowMapper {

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

  private static Instant toInstant(OffsetDateTime value) {
    return value == null ? null : value.toInstant();
  }
}
