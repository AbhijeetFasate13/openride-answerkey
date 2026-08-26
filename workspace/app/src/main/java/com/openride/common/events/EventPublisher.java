package com.openride.common.events;

import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/**
 * Shared producer wrapper: validates every envelope before it can leave the
 * process and sends synchronously (acks=all + idempotence set in config).
 */
@Component
public class EventPublisher {

  private static final Logger log = LoggerFactory.getLogger(EventPublisher.class);

  private final KafkaTemplate<String, String> kafka;
  private final long sendTimeoutMs;
  public EventPublisher(KafkaTemplate<String, String> kafka,
      @Value("${events.send-timeout-ms:5000}") long sendTimeoutMs) {
    this.kafka = kafka;
    this.sendTimeoutMs = sendTimeoutMs;
  }

  /** Blocking send; throws on failure so callers can decide (gap ADR-017).
   *  Guide 100: W3C trace context rides Kafka headers (A-1004). */
  public org.apache.kafka.clients.producer.RecordMetadata publish(String topic, String key,
      EventEnvelope envelope) {
    envelope.validate();
    try {
      var rec = new org.apache.kafka.clients.producer.ProducerRecord<>(
          topic, key, envelope.toJson());
      Map<String, String> tHeaders = new java.util.HashMap<>();
      com.openride.observability.TracingConfig.injectHeaders(tHeaders);
      tHeaders.forEach((k, v) -> rec.headers().add(k,
          v.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
      return kafka.send(rec).get(sendTimeoutMs, TimeUnit.MILLISECONDS).getRecordMetadata();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("publish interrupted", e);
    } catch (Exception e) {
      log.warn("[events] publish failed topic={} key={} type={}: {}",
          topic, key, envelope.eventType(), e.toString());
      throw new IllegalStateException("kafka publish failed", e);
    }
  }
}
