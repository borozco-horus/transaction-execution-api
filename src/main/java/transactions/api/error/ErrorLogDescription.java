package transactions.api.error;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;

// Database and driver messages can echo row values such as accountId, so only types, the SQLState
// and stack frames are logged, never a message or the throwable itself.
public final class ErrorLogDescription {

  private static final int MAX_LOGGED_FRAMES = 50;

  private ErrorLogDescription() {}

  static String withRootCauseFrames(Throwable error) {
    return of(error) + rootCauseFrames(error);
  }

  static String of(Throwable error) {
    var chain = causeChain(error);
    var sqlState =
        chain.stream()
            .filter(SQLException.class::isInstance)
            .map(cause -> ((SQLException) cause).getSQLState())
            .findFirst()
            .orElse(null);
    return "errorType=%s, rootCauseType=%s, sqlState=%s"
        .formatted(
            error.getClass().getName(),
            chain.getLast().getClass().getName(),
            sqlState == null ? "-" : sqlState);
  }

  private static String rootCauseFrames(Throwable error) {
    var frames = causeChain(error).getLast().getStackTrace();
    var text = new StringBuilder();
    for (var i = 0; i < Math.min(frames.length, MAX_LOGGED_FRAMES); i++) {
      text.append(
          "\nat %s.%s:%d"
              .formatted(
                  frames[i].getClassName(), frames[i].getMethodName(), frames[i].getLineNumber()));
    }
    return text.toString();
  }

  // A cause cycle ends the chain at the first repeated throwable.
  private static List<Throwable> causeChain(Throwable error) {
    var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
    var chain = new ArrayList<Throwable>();
    for (var cause = error; cause != null && seen.add(cause); cause = cause.getCause()) {
      chain.add(cause);
    }
    return chain;
  }
}
