package transactions.api;

class InvalidRequestException extends RuntimeException {

  static final String MALFORMED_REQUEST = "MALFORMED_REQUEST";
  static final String INVALID_FIELD_VALUE = "INVALID_FIELD_VALUE";
  static final String MISSING_FIELD = "MISSING_FIELD";
  static final String FIELD_TOO_LONG = "FIELD_TOO_LONG";

  private final String code;
  private final String field;

  InvalidRequestException(String code, String field) {
    super(code + (field == null ? "" : ": " + field));
    this.code = code;
    this.field = field;
  }

  String code() {
    return code;
  }

  String field() {
    return field;
  }
}
