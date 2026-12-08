package transactions.infrastructure.persistence;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import transactions.application.query.TransactionFilter;
import transactions.application.query.TransactionQueryRepository;
import transactions.domain.Transaction;

@Repository
public class JdbcTransactionQueryRepository implements TransactionQueryRepository {

  private final JdbcClient jdbc;

  public JdbcTransactionQueryRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public Optional<Transaction> findById(UUID id) {
    return jdbc.sql("SELECT " + TransactionRowMapper.COLUMNS + " FROM transactions WHERE id = :id")
        .param("id", id)
        .query(TransactionRowMapper::mapRow)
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
            "SELECT "
                + TransactionRowMapper.COLUMNS
                + " FROM transactions "
                + where
                + "ORDER BY created_at DESC, id DESC LIMIT :limit OFFSET :offset");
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
        .query(TransactionRowMapper::mapRow)
        .list();
  }
}
