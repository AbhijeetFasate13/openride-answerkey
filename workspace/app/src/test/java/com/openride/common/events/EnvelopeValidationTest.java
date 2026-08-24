package com.openride.common.events;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Guide 060 task 2 check: unit tests reject malformed envelopes. */
public class EnvelopeValidationTest {

  private EventEnvelope valid() {
    return new EventEnvelope(UuidV7.generate(), "trip.driver_assigned", 1,
        "trip_" + UUID.randomUUID(), java.time.Instant.now().toString(), "app",
        "0af7651916cd43dd8448eb211c80319c", Map.of());
  }

  @Test
  void validEnvelopePasses() {
    assertThatCode(valid()::validate).doesNotThrowAnyException();
  }

  @Test
  void rejectsV4RandomUuidAsEventId() {
    var e = new EventEnvelope(UUID.randomUUID(), valid().eventType(), 1,
        valid().aggregateId(), valid().occurredAt(), "app",
        valid().traceId(), Map.of());
    assertThatThrownBy(e::validate).isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("uuid-v7");
  }

  @Test
  void rejectsBadEventType() {
    var e = new EventEnvelope(valid().eventId(), "TRIP-EVENT", 1, valid().aggregateId(),
        valid().occurredAt(), "app", valid().traceId(), Map.of());
    assertThatThrownBy(e::validate).hasMessageContaining("event_type");
  }

  @Test
  void rejectsNonPositiveVersion() {
    var e = new EventEnvelope(valid().eventId(), valid().eventType(), 0,
        valid().aggregateId(), valid().occurredAt(), "app", valid().traceId(), Map.of());
    assertThatThrownBy(e::validate).hasMessageContaining("version");
  }

  @Test
  void rejectsMissingAggregate() {
    var e = new EventEnvelope(valid().eventId(), valid().eventType(), 1, "",
        valid().occurredAt(), "app", valid().traceId(), Map.of());
    assertThatThrownBy(e::validate).hasMessageContaining("aggregate_id");
  }

  @Test
  void rejectsUnparseableOccurredAt() {
    var e = new EventEnvelope(valid().eventId(), valid().eventType(), 1,
        valid().aggregateId(), "yesterday-ish", "app", valid().traceId(), Map.of());
    assertThatThrownBy(e::validate).hasMessageContaining("occurred_at");
  }

  @Test
  void rejectsBadTraceIdAndNullPayload_andListsAllProblems() {
    var e = new EventEnvelope(null, null, -1, null, null, null, "xyz", null);
    assertThatThrownBy(e::validate)
        .hasMessageContaining("event_id")
        .hasMessageContaining("event_type")
        .hasMessageContaining("version")
        .hasMessageContaining("aggregate_id")
        .hasMessageContaining("occurred_at")
        .hasMessageContaining("producer")
        .hasMessageContaining("trace_id")
        .hasMessageContaining("payload");
  }
}
