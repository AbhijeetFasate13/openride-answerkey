package com.openride.common.events;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;

/**
 * Guide 060 task 6 checks:
 * (a) per-key ordering holds ACROSS PRODUCER RESTARTS (same key → one
 *     partition → log order = emit order);
 * (b) cross-KEY reordering is allowed and OBSERVED — keys hash to partitions
 *     independently, so the log's total order interleaves keys arbitrarily.
 */
public class OrderingProofIT extends KafkaIntegrationTest {

  private static final String BOOT = KAFKA.getBootstrapServers()
      .replace("PLAINTEXT://", "").replaceFirst("localhost", "127.0.0.1");

  private String createTopic(String name) throws Exception {
    try (Admin admin = Admin.create(Map.of("bootstrap.servers", BOOT))) {
      admin.createTopics(List.of(new NewTopic(name, 6, (short) 1))).all().get();
    }
    return name;
  }

  private KafkaProducer<String, String> newProducer() {
    Properties p = new Properties();
    p.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, BOOT);
    p.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG,
        org.apache.kafka.common.serialization.StringSerializer.class.getName());
    p.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG,
        org.apache.kafka.common.serialization.StringSerializer.class.getName());
    p.put(ProducerConfig.ACKS_CONFIG, "all");
    p.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
    return new KafkaProducer<>(p);
  }

  private List<ConsumerRecord<String, String>> consumeAll(String topic, int expected) {
    List<ConsumerRecord<String, String>> out = new ArrayList<>();
    try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(Map.of(
        "bootstrap.servers", BOOT,
        "group.id", "order-" + UUID.randomUUID(),
        "key.deserializer", org.apache.kafka.common.serialization.StringDeserializer.class
            .getName(),
        "value.deserializer", org.apache.kafka.common.serialization.StringDeserializer.class
            .getName(),
        "auto.offset.reset", "earliest",
        "enable.auto.commit", true))) {
      consumer.subscribe(List.of(topic));
      var deadline = System.currentTimeMillis() + 120_000;
      var quietSince = 0L;
      while (System.currentTimeMillis() < deadline) {
        var batch = consumer.poll(Duration.ofMillis(500));
        if (batch.isEmpty()) {
          if (out.size() >= expected && System.currentTimeMillis() - quietSince > 1500) {
            break;
          }
          continue;
        }
        quietSince = System.currentTimeMillis();
        batch.forEach(out::add);
      }
    }
    return out;
  }

  @Test
  void sameKeyOrderSurvivesProducerRestarts() throws Exception {
    String topic = createTopic("order.same." + UUID.randomUUID());
    String key = "trip_" + UUID.randomUUID();
    int total = 1000;
    int emitted = 0;
    KafkaProducer<String, String> producer = newProducer();
    try {
      while (emitted < total) {
        // producer restart every 200 sends: a NEW idempotent session must not
        // disturb per-partition order
        if (emitted > 0 && emitted % 200 == 0) {
          producer.close(Duration.ofSeconds(10));
          producer = newProducer();
        }
        var rec = new ProducerRecord<>(topic, key,
            "{\"seq\":" + emitted + ",\"eid\":\"" + UuidV7.generate() + "\"}");
        producer.send(rec).get(); // sync: emission order is well defined
        emitted++;
      }
    } finally {
      producer.close(Duration.ofSeconds(10));
    }

    var records = consumeAll(topic, total);
    assertThat(records).hasSize(total);
    Set<Integer> seenPartitions = new HashSet<>();
    List<Integer> seq = new ArrayList<>();
    for (var r : records) {
      seenPartitions.add(r.partition());
      seq.add(new com.fasterxml.jackson.databind.ObjectMapper()
          .readTree(r.value()).get("seq").asInt());
    }
    assertThat(seenPartitions).hasSize(1); // one key → one partition
    assertThat(seq).isSorted().containsExactlyInAnyOrderElementsOf(
        java.util.stream.IntStream.range(0, total).boxed().toList());
    // strict: exactly ascending 0..999
    for (int i = 0; i < seq.size(); i++) {
      assertThat(seq.get(i)).isEqualTo(i);
    }
  }

  @Test
  void crossKeyReorderingObservedAndExplained() throws Exception {
    String topic = createTopic("order.cross." + UUID.randomUUID());
    int total = 1000;
    KafkaProducer<String, String> producer = newProducer();
    try {
      for (int i = 0; i < total; i++) {
        String key = "trip_" + UUID.randomUUID(); // EVERY event its own key
        var rec = new ProducerRecord<>(topic, key,
            "{\"seq\":" + i + ",\"eid\":\"" + UuidV7.generate() + "\"}");
        producer.send(rec).get();
      }
    } finally {
      producer.close(Duration.ofSeconds(10));
    }

    var records = consumeAll(topic, total);
    assertThat(records).hasSize(total);

    // 1. completeness: every emitted seq arrives exactly once
    Set<Integer> seqs = new HashSet<>();
    for (var r : records) {
      seqs.add(new com.fasterxml.jackson.databind.ObjectMapper()
          .readTree(r.value()).get("seq").asInt());
    }
    assertThat(seqs).containsExactlyInAnyOrderElementsOf(
        java.util.stream.IntStream.range(0, total).boxed().toList());

    // 2. WHY reordering is allowed: keys spread over MULTIPLE partitions and
    //    each partition keeps its own order — the merged stream interleaves.
    long distinctPartitions = records.stream().map(ConsumerRecord::partition).distinct().count();
    assertThat(distinctPartitions).isGreaterThan(1);

    boolean inversionSeen = false;
    int maxSeqSoFar = -1;
    for (var r : records) {
      int s = new com.fasterxml.jackson.databind.ObjectMapper()
          .readTree(r.value()).get("seq").asInt();
      if (s < maxSeqSoFar) {
        inversionSeen = true;
        break;
      }
      maxSeqSoFar = Math.max(maxSeqSoFar, s);
    }
    assertThat(inversionSeen)
        .as("with %d independent keys over %d partitions the merged consumption "
            + "order must interleave keys (an earlier-emitted key can land after "
            + "a later-emitted one)", total, distinctPartitions)
        .isTrue();
  }
}
