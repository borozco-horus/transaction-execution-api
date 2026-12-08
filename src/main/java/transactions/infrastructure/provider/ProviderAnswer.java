package transactions.infrastructure.provider;

import transactions.application.command.ProviderOutcome;

record ProviderAnswer(ProviderOutcome outcome, boolean failure) {}
