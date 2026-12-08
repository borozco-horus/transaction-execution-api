package transactions.infrastructure.provider;

import java.time.Duration;

/** The wait before a retry; a seam so tests observe the waits without sleeping. */
@FunctionalInterface
interface Backoff {

  void pause(Duration wait) throws InterruptedException;
}
