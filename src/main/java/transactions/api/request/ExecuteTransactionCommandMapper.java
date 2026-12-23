package transactions.api.request;

import org.springframework.http.HttpHeaders;
import transactions.api.error.InvalidRequestException;
import transactions.api.error.RequestError;
import transactions.application.command.ExecuteTransactionCommand;

public final class ExecuteTransactionCommandMapper {

  private ExecuteTransactionCommandMapper() {}

  // Body errors are reported before header errors.
  public static ExecuteTransactionCommand toCommand(
      ExecuteTransactionRequest body, HttpHeaders headers) {
    if (body == null) {
      throw InvalidRequestException.of(RequestError.MALFORMED_REQUEST);
    }
    var valid = body.validated();
    return valid.toCommand(IdempotencyKeyHeader.parse(headers));
  }
}
