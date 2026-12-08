package transactions.infrastructure.provider;

import transactions.application.command.ProviderOutcome;

/** The outcome of a call that was sent, and whether it counts as a failure for the breaker. */
record ProviderAnswer(ProviderOutcome outcome, boolean failure) {}
