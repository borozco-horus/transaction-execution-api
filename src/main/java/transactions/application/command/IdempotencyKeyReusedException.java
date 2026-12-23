package transactions.application.command;

public class IdempotencyKeyReusedException extends RuntimeException {

  public IdempotencyKeyReusedException() {
    super("Idempotency key was already used with different request content");
  }
}
