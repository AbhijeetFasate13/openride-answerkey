package com.openride.webhook;

import java.nio.charset.StandardCharsets;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** HMAC-SHA256 over "{timestamp}.{body}" — contract §3. */
public final class WebhookSigner {

  private static final char[] HEX = "0123456789abcdef".toCharArray();

  private WebhookSigner() { }

  public static String sign(String secret, String timestamp, String body) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      byte[] out = mac.doFinal((timestamp + "." + body).getBytes(StandardCharsets.UTF_8));
      StringBuilder sb = new StringBuilder(out.length * 2);
      for (byte b : out) {
        sb.append(HEX[(b >> 4) & 0xf]).append(HEX[b & 0xf]);
      }
      return sb.toString();
    } catch (Exception e) {
      throw new IllegalStateException("hmac failure", e);
    }
  }
}
