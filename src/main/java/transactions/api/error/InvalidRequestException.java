package transactions.api.error;

public class InvalidRequestException extends RuntimeException {

  private final RequestError error;
  private final String field;

  private InvalidRequestException(RequestError error, String field) {
    super(error + (field == null ? "" : ": " + field));
    this.error = error;
    this.field = field;
  }

  public static InvalidRequestException of(RequestError error) {
    return new InvalidRequestException(error, null);
  }

  public static InvalidRequestException of(RequestError error, String field) {
    return new InvalidRequestException(error, field);
  }

  public RequestError error() {
    return error;
  }

  public String code() {
    return error.name();
  }

  public String field() {
    return field;
  }
}
