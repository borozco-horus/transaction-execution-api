package transactions.application.command;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import transactions.domain.TransactionOrder;

/** SHA-256 over the canonical request fields, encoded as in spec A9. */
final class RequestHash {

  private RequestHash() {}

  static byte[] of(String accountId, TransactionOrder order, String description) {
    var stream = new ByteArrayOutputStream();
    write(stream, accountId);
    write(stream, order.type().name());
    write(stream, order.amount().toPlainString());
    write(stream, order.currency());
    write(stream, description);
    try {
      return MessageDigest.getInstance("SHA-256").digest(stream.toByteArray());
    } catch (NoSuchAlgorithmException e) {
      // Every Java platform is required to provide SHA-256.
      throw new IllegalStateException(e);
    }
  }

  private static void write(ByteArrayOutputStream stream, String field) {
    if (field == null) {
      stream.writeBytes(ByteBuffer.allocate(Integer.BYTES).putInt(-1).array());
      return;
    }
    var bytes = field.getBytes(StandardCharsets.UTF_8);
    stream.writeBytes(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
    stream.writeBytes(bytes);
  }
}
