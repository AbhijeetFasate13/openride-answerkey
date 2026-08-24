package com.openride.common.events;

import java.security.SecureRandom;
import java.util.UUID;

/** RFC 9562 UUIDv7: 48-bit unix-ms timestamp, version 7, RFC variant. */
public final class UuidV7 {

  private static final SecureRandom RND = new SecureRandom();

  private UuidV7() {}

  public static UUID generate() {
    long ts = System.currentTimeMillis();
    long msb = (ts << 16) | 0x7000L | (RND.nextInt() & 0x0FFFL);
    long lsb = 0x8000000000000000L | ((RND.nextLong() & 0x3FFFFFFFFFFFFFFFL));
    return new UUID(msb, lsb);
  }

  /** True when the UUID carries version nibble 7 and the RFC variant bits. */
  public static boolean isV7(UUID id) {
    return id.version() == 7 && id.variant() == 2;
  }
}
