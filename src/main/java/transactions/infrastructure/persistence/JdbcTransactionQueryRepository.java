package transactions.infrastructure.persistence;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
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
    var criteria = Criterion.presentIn(filter);
    var where =
        criteria.isEmpty()
            ? ""
            : "WHERE "
                + criteria.stream().map(Criterion::predicate).collect(Collectors.joining(" AND "))
                + " ";
    var statement =
        jdbc.sql(
            "SELECT "
                + TransactionRowMapper.COLUMNS
                + " FROM transactions "
                + where
                + "ORDER BY created_at DESC, id DESC LIMIT :limit OFFSET :offset");
    for (var criterion : criteria) {
      statement = statement.param(criterion.parameter(), criterion.value());
    }
    return statement
        .param("limit", limit)
        .param("offset", offset)
        .query(TransactionRowMapper::mapRow)
        .list();
  }

  // One equality test per filter component that was given; columns and parameter names are
  // constants, so no client text reaches the SQL string.
  private record Criterion(String column, String parameter, Object value) {

    static List<Criterion> presentIn(TransactionFilter filter) {
      return Stream.of(
              new Criterion("account_id", "accountId", filter.accountId()),
              new Criterion("status", "status", name(filter.status())),
              new Criterion("type", "type", name(filter.type())))
          .filter(criterion -> criterion.value() != null)
          .toList();
    }

    String predicate() {
      return column + " = :" + parameter;
    }

    private static String name(Enum<?> value) {
      return value == null ? null : value.name();
    }
  }
}
