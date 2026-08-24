package com.openride.notify;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

/**
 * Notification consumer group (guide 060 task 4): consumes trip.events,
 * persists driver_assigned/trip_started notifications idempotently by
 * event_id, commits offsets MANUALLY only after successful handling.
 */
@Component
public class NotificationConsumer {

  private static final Logger log = LoggerFactory.getLogger(NotificationConsumer.class);

  private final NotificationDao dao;

  public NotificationConsumer(NotificationDao dao) {
    this.dao = dao;
  }

  @KafkaListener(
      topics = "trip.events",
      groupId = "${events.notification-group:notification}",
      containerFactory = "manualAckContainerFactory")
  public void onTripEvent(ConsumerRecord<String, String> record, Acknowledgment ack) {
    try {
      JsonNode node = MAPPER.readTree(record.value());
      String eventType = node.get("event_type").asText();
      UUID eventId = UUID.fromString(node.get("event_id").asText());
      // malformed records are UNRETRYABLE: ack + count them, never block the
      // partition on a poison pill (F-060-08b)
      if (eventType.equals("trip.driver_assigned") || eventType.equals("trip.started")) {
        UUID tripId = UUID.fromString(
            node.get("aggregate_id").asText().replaceFirst("^trip_", ""));
        boolean fresh = dao.insert(eventId, tripId, eventType);
        if (!fresh) {
          log.info("[notify] duplicate event {} redelivered (partition={} offset={}) — deduped",
              eventId, record.partition(), record.offset());
        }
      }
      ack.acknowledge();
    } catch (IllegalArgumentException | com.fasterxml.jackson.core.JacksonException e) {
      registry.counter("kafka.notifications.malformed").increment();
      log.warn("[notify] unparseable record dropped (partition={} offset={}): {}",
          record.partition(), record.offset(), e.toString());
      ack.acknowledge();
    } catch (Exception e) {
      // transient failure: do NOT commit; the record will be redelivered
      log.warn("[notify] handling failed partition={} offset={}: {}",
          record.partition(), record.offset(), e.toString());
    }
  }

  private static final com.fasterxml.jackson.databind.ObjectMapper MAPPER =
      new com.fasterxml.jackson.databind.ObjectMapper();
  @org.springframework.beans.factory.annotation.Autowired
  private io.micrometer.core.instrument.MeterRegistry registry;
}
