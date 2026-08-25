package com.openride.common.events;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.UUID;

/**
 * Contracted event envelope (guide 060 §3). Every event, every topic.
 * Serialization shape uses snake_case keys exactly as contracted.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record EventEnvelope(
    UUID eventId,
    String eventType,
    int version,
    String aggregateId,
    String occurredAt,
    String producer,
    String traceId,
    Map<String, Object> payload) {

  public static final int CURRENT_VERSION = 1;

  /** @throws IllegalArgumentException with ALL violations listed, or nothing. */
  public void validate() {
    var problems = new java.util.ArrayList<String>();
    if (eventId == null) {
      problems.add("event_id missing");
    } else if (!UuidV7.isV7(eventId)) {
      problems.add("event_id must be uuid-v7");
    }
    if (eventType == null || !eventType.matches("[a-z]+(\\.[a-z_]+)+")) {
      problems.add("event_type must be dotted lowercase (e.g. trip.driver_assigned)");
    }
    if (version < 1) {
      problems.add("version must be >= 1");
    }
    if (aggregateId == null || aggregateId.isBlank()) {
      problems.add("aggregate_id required");
    }
    if (occurredAt == null) {
      problems.add("occurred_at missing");
    } else {
      try {
        Instant.parse(occurredAt);
      } catch (DateTimeParseException e) {
        problems.add("occurred_at must be ISO-8601 instant");
      }
    }
    if (producer == null || producer.isBlank()) {
      problems.add("producer required");
    }
    if (traceId == null || !traceId.matches("[0-9a-f]{32}")) {
      problems.add("trace_id must be 32 lowercase hex chars");
    }
    if (payload == null) {
      problems.add("payload required (may be empty object)");
    }
    if (!problems.isEmpty()) {
      throw new IllegalArgumentException("malformed envelope: " + String.join("; ", problems));
    }
  }

  public String toJson() {
    var sb = new StringBuilder("{");
    sb.append("\"event_id\":\"").append(eventId).append('"');
    sb.append(",\"event_type\":\"").append(eventType).append('"');
    sb.append(",\"version\":").append(version);
    sb.append(",\"aggregate_id\":\"").append(aggregateId).append('"');
    sb.append(",\"occurred_at\":\"").append(occurredAt).append('"');
    sb.append(",\"producer\":\"").append(producer).append('"');
    sb.append(",\"trace_id\":\"").append(traceId).append('"');
    sb.append(",\"payload\":").append(payloadJson());
    return sb.append('}').toString();
  }

  private String payloadJson() {
    try {
      return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(payload);
    } catch (Exception e) {
      throw new IllegalStateException("payload not serializable", e);
    }
  }
}
