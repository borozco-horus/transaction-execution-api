package transactions.api.request;

import org.springframework.http.HttpHeaders;
import transactions.api.error.InvalidRequestException;
import transactions.api.error.RequestError;

public final class IdempotencyKeyHeader {

  private static final String NAME = "Idempotency-Key";
  private static final int MAX_LENGTH = 64;

  private IdempotencyKeyHeader() {}

  /**
   * Returns null when the header is absent. Raw field values are read because {@code @RequestHeader
   * String} joins repeated fields with commas, which would hide a second field and turn it into
   * part of the key (spec D8).
   */
  public static String parse(HttpHeaders headers) {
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

  // Spec D8: 0x21 to 0x7E, so no space, control or non-ASCII character.
  private static boolean isPrintableAscii(String key) {
    return key.chars().allMatch(c -> c >= '!' && c <= '~');
  }
}
