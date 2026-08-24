package com.openride.common.events;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.slf4j.MDC;

/** Factory for contract-valid envelopes produced by this app. */
public final class Envelopes {

  public static final String PRODUCER = "app";

  private Envelopes() {}

  /**
   * trace_id comes from the MDC when a tracing bridge is present; until guide
   * 100 introduces real OpenTelemetry, absent context yields a random 32-hex
   * id (documented as A-602 accepted-for-now).
   */
  public static EventEnvelope create(String eventType, String aggregateId,
      Map<String, Object> payload) {
    String trace = MDC.get("traceId");
    if (trace == null) {
      var hex = new StringBuilder(32);
      while (hex.length() < 32) {
        hex.append(String.format("%08x", UUID.randomUUID().hashCode()));
      }
      trace = hex.substring(0, 32);
    }
    return new EventEnvelope(UuidV7.generate(), eventType, EventEnvelope.CURRENT_VERSION,
        aggregateId, Instant.now().toString(), PRODUCER, trace, payload);
  }
}
