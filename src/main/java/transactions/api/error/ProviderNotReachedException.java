package transactions.api.error;

import java.util.UUID;

/** The transaction was stored as FAILED because no request reached the provider (spec D2). */
public class ProviderNotReachedException extends RuntimeException {

  private final UUID transactionId;

  public ProviderNotReachedException(UUID transactionId) {
    super("Provider not reached");
    this.transactionId = transactionId;
  }

  public UUID transactionId() {
    return transactionId;
  }
}
