package transactions.application.command;

import java.math.BigDecimal;
import java.time.Instant;

public sealed interface ProviderOutcome {

  record Approved(String transactionId, BigDecimal balance, Instant executedAt)
      implements ProviderOutcome {}

  record Rejected(String code, String message) implements ProviderOutcome {}

  // cause is http-<status> or an exception class name, never a body or a message (spec D10).
  record Unknown(String cause) implements ProviderOutcome {}

  record NotReached() implements ProviderOutcome {}
}
