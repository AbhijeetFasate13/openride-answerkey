package com.openride.analytics;

import com.fasterxml.jackson.databind.JsonNode;
import com.openride.common.events.EventEnvelope;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Analytics ingestion consumer (guide 090, contract §3): group `analytics`
 * over trip/driver/payment events. Idempotency is layered (A-893): the PG
 * inbox gate (070 machinery) decides delivery; ClickHouse ReplacingMergeTree
 * + FINAL reads are the crash-window safety net.
 */
@Component
@ConditionalOnProperty(value = "analytics.enabled", havingValue = "true")
public class AnalyticsConsumer {

  private static final Logger log = LoggerFactory.getLogger(AnalyticsConsumer.class);
  private static final com.fasterxml.jackson.databind.ObjectMapper MAPPER =
      new com.fasterxml.jackson.databind.ObjectMapper();

  private final JdbcTemplate jdbc;                 // PG inbox gate
  private final TransactionTemplate tx;
  private final ChClient ch;
  private final Timer freshness;
  private final String consumerGroup;

  public AnalyticsConsumer(JdbcTemplate jdbc, TransactionTemplate tx, ChClient ch,
      MeterRegistry registry,
      @Value("${events.notification-group:notification}") String consumerGroup) {
    this.jdbc = jdbc;
    this.tx = tx;
    this.ch = ch;
    this.consumerGroup = consumerGroup;
    this.freshness = Timer.builder("analytics_freshness_seconds")
        .description("event occurred_at → visible-in-ClickHouse")
        .register(registry);
  }

  @KafkaListener(topics = {"trip.events", "driver.events", "payment.events"},
      groupId = "${events.analytics-group:analytics}",
      containerFactory = "manualAckContainerFactory")
  public void onEvent(ConsumerRecord<String, String> record, Acknowledgment ack) {
    io.opentelemetry.api.trace.Span consumeSpan = com.openride.observability.KafkaTrace
        .startConsume(com.openride.observability.KafkaTrace.extract(record.headers()),
            record);
    io.opentelemetry.context.Scope consumeScope =
        com.openride.observability.KafkaTrace.makeCurrent(consumeSpan);
    try {
      EventEnvelope env = MAPPER.readValue(record.value(), EventEnvelope.class);
      JsonNode payload = MAPPER.readTree(record.value()).get("payload");

      boolean firstDelivery = Boolean.TRUE.equals(tx.execute(status -> {
        int n = jdbc.update(
            "INSERT INTO processed_events (event_id, consumer) VALUES (?, ?) "
                + "ON CONFLICT (event_id, consumer) DO NOTHING",
            env.eventId().toString(), "analytics");
        return n > 0;
      }));
      if (!firstDelivery) {
        com.openride.observability.KafkaTrace.end(consumeSpan, null);
        consumeScope.close();
        ack.acknowledge();                           // duplicate: zero rows
        return;
      }

      // CH DateTime64 wants 'yyyy-MM-dd HH:mm:ss[.SSS]' in UTC, not ISO-T.
      java.time.format.DateTimeFormatter CH_TS =
          java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
              .withZone(java.time.ZoneOffset.UTC);
      List<String[]> batch = new ArrayList<>(1);
      batch.add(new String[] {
          env.eventId().toString(), env.eventType(), env.aggregateId(),
          CH_TS.format(Instant.parse(env.occurredAt())), payload.toString()});
      ch.insertRawBatch(batch);

      if (env.eventType().startsWith("trip.")) {
        ch.foldTrip(env.aggregateId());
        freshness.record(java.time.Duration.between(
            Instant.parse(env.occurredAt()), Instant.now()));
      } else if (env.eventType().startsWith("payment.")) {
        ch.foldPayment(env.aggregateId());
      }
      com.openride.observability.KafkaTrace.end(consumeSpan, null);
      consumeScope.close();
      ack.acknowledge();
    } catch (Exception e) {
      com.openride.observability.KafkaTrace.end(consumeSpan, e);
      try { consumeScope.close(); } catch (Exception ignored) { }
      // malformed/transient: log + ack poison pills (F-060-08b lesson)
      log.warn("[analytics] record dropped (partition={} offset={}): {}",
          record.partition(), record.offset(), e.toString());
      ack.acknowledge();
    }
  }
}
