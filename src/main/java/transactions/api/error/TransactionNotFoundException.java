package transactions.api.error;

public class TransactionNotFoundException extends RuntimeException {

  public TransactionNotFoundException() {
    super("Transaction not found");
  }
}
