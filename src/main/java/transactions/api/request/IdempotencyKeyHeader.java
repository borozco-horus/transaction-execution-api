package transactions.api.request;

import org.springframework.http.HttpHeaders;
import transactions.api.error.InvalidRequestException;
import transactions.api.error.RequestError;

final class IdempotencyKeyHeader {

  private static final String NAME = "Idempotency-Key";
  private static final int MAX_LENGTH = 64;

  private IdempotencyKeyHeader() {}

  static String parse(HttpHeaders headers) {
    // @RequestHeader String would join repeated headers with commas and hide a duplicate.
    var values = headers.get(NAME);
    if (values == null) {
      return null;
    }
    if (values.size() != 1) {
      throw InvalidRequestException.of(RequestError.INVALID_IDEMPOTENCY_KEY);
    }
    var key = values.getFirst();
    if (key.isEmpty() || key.length() > MAX_LENGTH || !isPrintableAscii(key)) {
      throw InvalidRequestException.of(RequestError.INVALID_IDEMPOTENCY_KEY);
    }
    return key;
  }

  private static boolean isPrintableAscii(String key) {
    return key.chars().allMatch(c -> c >= '!' && c <= '~');
  }
}
