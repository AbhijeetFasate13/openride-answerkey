package com.openride.common.events;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.KafkaTemplate;

/** Guide 060 task 1 check: produce/consume round-trip on a real broker. */
public class KafkaRoundTripIT extends KafkaIntegrationTest {

  @Autowired KafkaTemplate<String, String> kafkaTemplate;

  @Test
  void envelopeRoundTripsThroughBroker() throws Exception {
    EventEnvelope sent = Envelopes.create("trip.requested",
        "trip_" + UUID.randomUUID(), Map.of("rider", "r-1"));

    kafkaTemplate.send("trip.events", sent.aggregateId(), sent.toJson()).get();

    List<String> received = new CopyOnWriteArrayList<>();
    AtomicBoolean done = new AtomicBoolean(false);
    try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(Map.of(
        "bootstrap.servers", KAFKA.getBootstrapServers().replace("PLAINTEXT://", "")
            .replaceFirst("localhost", "127.0.0.1"),
        "group.id", "roundtrip-" + UUID.randomUUID(),
        "key.deserializer", org.apache.kafka.common.serialization.StringDeserializer.class
            .getName(),
        "value.deserializer", org.apache.kafka.common.serialization.StringDeserializer.class
            .getName(),
        "auto.offset.reset", "earliest",
        "enable.auto.commit", true))) {
      consumer.subscribe(List.of("trip.events"));
      var deadline = System.currentTimeMillis() + 30_000;
      while (!done.get() && System.currentTimeMillis() < deadline) {
        for (ConsumerRecord<String, String> r : consumer.poll(Duration.ofMillis(500))) {
          if (r.value().contains("\"event_id\":\"" + sent.eventId() + "\"")) {
            received.add(r.value());
            done.set(true);
          }
        }
      }
    }

    assertThat(received).hasSize(1);
    assertThat(received.get(0)).contains("\"event_type\":\"trip.requested\"");
    // key = aggregate id → per-key ordering domain
    assertThat(sent.aggregateId()).startsWith("trip_");
    assertThat(UuidV7.isV7(sent.eventId())).isTrue();
  }
}
