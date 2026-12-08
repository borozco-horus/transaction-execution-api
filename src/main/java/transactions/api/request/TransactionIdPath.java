package transactions.api.request;

import java.util.UUID;
import java.util.regex.Pattern;
import transactions.api.error.InvalidRequestException;

public final class TransactionIdPath {

  // UUID.fromString accepts "1-1-1-1-1", so the canonical 8-4-4-4-12 form is checked first.
  private static final Pattern CANONICAL_UUID =
      Pattern.compile(
          "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

  private TransactionIdPath() {}

  public static UUID parse(String id) {
    if (!CANONICAL_UUID.matcher(id).matches()) {
      throw new InvalidRequestException("INVALID_TRANSACTION_ID", null);
    }
    return UUID.fromString(id);
  }
}
