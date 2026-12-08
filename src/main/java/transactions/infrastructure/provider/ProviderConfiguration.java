package transactions.infrastructure.provider;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import transactions.application.command.TransactionProvider;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ProviderProperties.class)
public class ProviderConfiguration {

  @Bean
  TransactionProvider transactionProvider(ProviderProperties properties) {
    return new HttpTransactionProvider(properties);
  }
}
