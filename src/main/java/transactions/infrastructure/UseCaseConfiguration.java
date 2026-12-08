package transactions.infrastructure;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import transactions.application.ExecuteTransaction;
import transactions.application.QueryTransactions;
import transactions.application.TransactionProvider;
import transactions.application.command.TransactionCommandRepository;
import transactions.application.query.TransactionQueryRepository;

@Configuration(proxyBeanMethods = false)
public class UseCaseConfiguration {

  @Bean
  Clock clock() {
    return Clock.systemUTC();
  }

  @Bean
  ExecuteTransaction executeTransaction(
      TransactionCommandRepository repository, TransactionProvider provider, Clock clock) {
    return new ExecuteTransaction(repository, provider, clock);
  }

  @Bean
  QueryTransactions queryTransactions(TransactionQueryRepository repository) {
    return new QueryTransactions(repository);
  }
}
