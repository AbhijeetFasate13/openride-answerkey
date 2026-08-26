package com.openride.notify;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Inbox-protocol consumer (guide 070 task 4/5): within ONE db transaction →
 * insert inbox row (conflict ⇒ skip) + apply effect + commit; offset commit
 * LAST. Effect and dedup share fate (E-1). Stale lifecycle events are
 * classified IGNORED instead of applied (E-2).
 */
@Component
public class NotificationConsumer {

  private static final Logger log = LoggerFactory.getLogger(NotificationConsumer.class);
  private static final com.fasterxml.jackson.databind.ObjectMapper MAPPER =
      new com.fasterxml.jackson.databind.ObjectMapper();

  /** Policy table order for trip lifecycle events (ADR-020). */
  static final java.util.List<String> LIFECYCLE_ORDER = java.util.List.of(
      "trip.requested", "trip.driver_assigned", "trip.started", "trip.completed",
      "trip.cancelled", "trip.expired");
  /** Events that terminate the aggregate — anything lifecycle-after is stale. */
  static final java.util.Set<String> TERMINAL = java.util.Set.of(
      "trip.completed", "trip.cancelled", "trip.expired");

  private final NotificationDao dao;
  private final org.springframework.jdbc.core.JdbcTemplate jdbc;
  private final TransactionTemplate tx;
  private final String consumerGroup;
  private final io.micrometer.core.instrument.MeterRegistry registry;

  public NotificationConsumer(NotificationDao dao, org.springframework.jdbc.core.JdbcTemplate jdbc,
      TransactionTemplate tx,
      @Value("${events.notification-group:notification}") String consumerGroup,
      io.micrometer.core.instrument.MeterRegistry registry) {
    this.dao = dao;
    this.jdbc = jdbc;
    this.tx = tx;
    this.consumerGroup = consumerGroup;
    this.registry = registry;
  }

  @KafkaListener(
      topics = "trip.events",
      groupId = "${events.notification-group:notification}",
      containerFactory = "manualAckContainerFactory")
  public void onTripEvent(ConsumerRecord<String, String> record, Acknowledgment ack) {
    io.opentelemetry.api.trace.Span consumeSpan = com.openride.observability.KafkaTrace
        .startConsume(com.openride.observability.KafkaTrace.extract(record.headers()),
            record);
    io.opentelemetry.context.Scope consumeScope =
        com.openride.observability.KafkaTrace.makeCurrent(consumeSpan);
    try {
      JsonNode node = MAPPER.readTree(record.value());
      String eventType = node.get("event_type").asText();
      UUID eventId = UUID.fromString(node.get("event_id").asText());
      UUID tripId = UUID.fromString(
          node.get("aggregate_id").asText().replaceFirst("^trip_", ""));
      Instant occurredAt = Instant.parse(node.get("occurred_at").asText());

      // one transaction: inbox row + effect share fate (E-1); offsets commit after
      tx.executeWithoutResult(status -> {
        int inserted = jdbc.update(
            "INSERT INTO processed_events (event_id, consumer) VALUES (?, ?) "
                + "ON CONFLICT (event_id, consumer) DO NOTHING",
            eventId.toString(), consumerGroup);
        if (inserted == 0) {
          log.info("[notify] duplicate event {} redelivered (partition={} offset={}) — deduped",
              eventId, record.partition(), record.offset());
          return;
        }
        if (isLifecycle(eventType)) {
          String classification = classify(tripId, eventType, occurredAt);
          if (!"APPLIED".equals(classification)) {
            log.info("[notify] event {} classified {} ({})", eventId, classification,
                eventType);
            jdbc.update(
                "INSERT INTO event_classification (event_id, consumer, classification, detail) "
                    + "VALUES (?, ?, ?, ?)",
                eventId, consumerGroup, classification,
                eventType + " vs prior state of trip " + tripId);
            return;
          }
          dao.insert(eventId, tripId, eventType);
        }
      });
      ack.acknowledge();
    } catch (IllegalArgumentException | com.fasterxml.jackson.core.JacksonException e) {
      // malformed records are UNRETRYABLE: ack + count them, never block the
      // partition on a poison pill (F-060-08b)
      registry.counter("kafka.notifications.malformed").increment();
      log.warn("[notify] unparseable record dropped (partition={} offset={}): {}",
          record.partition(), record.offset(), e.toString());
      com.openride.observability.KafkaTrace.end(consumeSpan, null);
      consumeScope.close();
      ack.acknowledge();
    } catch (Exception e) {
      com.openride.observability.KafkaTrace.end(consumeSpan, e);
      try { consumeScope.close(); } catch (Exception ignored) { }
      // transient failure: do NOT commit; the record will be redelivered
      log.warn("[notify] handling failed partition={} offset={}: {}",
          record.partition(), record.offset(), e.toString());
    }
  }

  boolean isLifecycle(String eventType) {
    return LIFECYCLE_ORDER.contains(eventType);
  }

  /**
   * E-2 policy (ADR-020): a lifecycle event arriving AFTER this trip already
   * reached a terminal state is IGNORED; otherwise APPLIED.
   */
  String classify(UUID tripId, String eventType, Instant occurredAt) {
    var last = dao.lastTerminal(tripId);
    if (last == null) {
      return "APPLIED";
    }
    return "IGNORED";
  }
}
