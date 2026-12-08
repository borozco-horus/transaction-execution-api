package transactions.infrastructure.persistence;

import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import transactions.application.command.KeyedTransaction;
import transactions.application.command.TransactionCommandRepository;
import transactions.domain.Transaction;

@Repository
public class JdbcTransactionCommandRepository implements TransactionCommandRepository {

  private static final String INSERT =
      "INSERT INTO transactions ("
          + TransactionTable.COLUMNS
          + ") VALUES ("
          + TransactionTable.PARAMETERS
          + ")";

  private static final String INSERT_IF_KEY_ABSENT =
      "INSERT INTO transactions ("
          + TransactionTable.COLUMNS
          + ", idempotency_key, request_hash) VALUES ("
          + TransactionTable.PARAMETERS
          + ", :idempotencyKey, :requestHash) ON CONFLICT (idempotency_key) DO NOTHING";

  private static final String SELECT_BY_IDEMPOTENCY_KEY =
      "SELECT "
          + TransactionTable.COLUMNS
          + ", request_hash FROM transactions WHERE idempotency_key = :idempotencyKey";

  private static final String UPDATE_IF_PENDING =
      """
      UPDATE transactions
      SET status = :status,
        provider_transaction_id = :providerTransactionId,
        balance_after = :balanceAfter,
        executed_at = :executedAt,
        rejection_code = :rejectionCode,
        rejection_message = :rejectionMessage
      WHERE id = :id AND status = 'PENDING'
      """;

  private static final String MARK_PENDING_IF_FAILED =
      "UPDATE transactions SET status = 'PENDING' WHERE id = :id AND status = 'FAILED'";

  private final JdbcClient jdbc;

  public JdbcTransactionCommandRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public void insert(Transaction pending) {
    TransactionTable.bind(jdbc.sql(INSERT), pending).update();
  }

  @Override
  public boolean insertIfKeyAbsent(Transaction pending, String idempotencyKey, byte[] requestHash) {
    var rows =
        TransactionTable.bind(jdbc.sql(INSERT_IF_KEY_ABSENT), pending)
            .param("idempotencyKey", idempotencyKey)
            .param("requestHash", requestHash)
            .update();
    return rows == 1;
  }

  @Override
  public Optional<KeyedTransaction> findByIdempotencyKey(String idempotencyKey) {
    return jdbc.sql(SELECT_BY_IDEMPOTENCY_KEY)
        .param("idempotencyKey", idempotencyKey)
        .query((rs, rowNum) ->
            new KeyedTransaction(
                TransactionRowMapper.mapRow(rs, rowNum), rs.getBytes("request_hash")))
        .optional();
  }

  @Override
  public boolean updateIfPending(Transaction completed) {
    var rows =
        jdbc.sql(UPDATE_IF_PENDING)
            .param("id", completed.id())
            .param("status", completed.status().name())
            .param("providerTransactionId", completed.providerTransactionId())
            .param("balanceAfter", completed.balanceAfter())
            .param("executedAt", TransactionTable.toOffsetDateTime(completed.executedAt()))
            .param("rejectionCode", completed.rejectionCode())
            .param("rejectionMessage", completed.rejectionMessage())
            .update();
    return rows == 1;
  }

  @Override
  public boolean markPendingIfFailed(UUID id) {
    return jdbc.sql(MARK_PENDING_IF_FAILED).param("id", id).update() == 1;
  }

  @Override
  public Optional<Transaction> findById(UUID id) {
    return TransactionTable.findById(jdbc, id);
  }
}
