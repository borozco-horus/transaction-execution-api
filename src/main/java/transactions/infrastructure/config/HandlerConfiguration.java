package transactions.infrastructure.config;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import transactions.application.command.ExecuteTransactionHandler;
import transactions.application.command.TransactionCommandRepository;
import transactions.application.command.TransactionProvider;
import transactions.application.query.GetTransactionByIdHandler;
import transactions.application.query.ListTransactionsHandler;
import transactions.application.query.TransactionQueryRepository;

@Configuration(proxyBeanMethods = false)
public class HandlerConfiguration {

  @Bean
  Clock clock() {
    return Clock.systemUTC();
  }

  @Bean
  ExecuteTransactionHandler executeTransactionHandler(
      TransactionCommandRepository repository, TransactionProvider provider, Clock clock) {
    return new ExecuteTransactionHandler(repository, provider, clock);
  }

  @Bean
  GetTransactionByIdHandler getTransactionByIdHandler(TransactionQueryRepository repository) {
    return new GetTransactionByIdHandler(repository);
  }

  @Bean
  ListTransactionsHandler listTransactionsHandler(TransactionQueryRepository repository) {
    return new ListTransactionsHandler(repository);
  }
}
