package transactions.api.error;

import java.util.UUID;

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
