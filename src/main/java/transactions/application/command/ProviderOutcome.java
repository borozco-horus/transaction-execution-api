package transactions.application.command;

import java.math.BigDecimal;
import java.time.Instant;

public sealed interface ProviderOutcome {

  record Approved(String transactionId, BigDecimal balance, Instant executedAt)
      implements ProviderOutcome {}

  record Rejected(String code, String message) implements ProviderOutcome {}

  record Unknown(String cause) implements ProviderOutcome {}

  record NotReached() implements ProviderOutcome {}
}
