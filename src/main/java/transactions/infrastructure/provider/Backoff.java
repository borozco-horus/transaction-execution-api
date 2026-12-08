package transactions.infrastructure.provider;

import java.time.Duration;

@FunctionalInterface
interface Backoff {

  void pause(Duration wait) throws InterruptedException;
}
