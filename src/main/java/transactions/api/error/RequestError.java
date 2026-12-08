package transactions.api.error;

/** The codes of a 400 answer; each name is the {@code code} property of the response. */
public enum RequestError {
  MALFORMED_REQUEST,
  UNKNOWN_FIELD,
  MISSING_FIELD,
  INVALID_FIELD_VALUE,
  FIELD_TOO_LONG,
  INVALID_IDEMPOTENCY_KEY,
  INVALID_TRANSACTION_ID,
  INVALID_QUERY_PARAMETER,
  UNKNOWN_QUERY_PARAMETER
}
