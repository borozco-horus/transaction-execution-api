package transactions.api;

class InvalidRequestException extends RuntimeException {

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
