package transactions.api.error;

public class InvalidRequestException extends RuntimeException {

  public static final String MALFORMED_REQUEST = "MALFORMED_REQUEST";
  public static final String INVALID_FIELD_VALUE = "INVALID_FIELD_VALUE";
  public static final String MISSING_FIELD = "MISSING_FIELD";
  public static final String FIELD_TOO_LONG = "FIELD_TOO_LONG";

  private final String code;
  private final String field;

  public InvalidRequestException(String code, String field) {
    super(code + (field == null ? "" : ": " + field));
    this.code = code;
    this.field = field;
  }

  public String code() {
    return code;
  }

  public String field() {
    return field;
  }
}
