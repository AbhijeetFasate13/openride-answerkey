package com.openride.common.events;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/**
 * Replay CLI core (guide 060 task 8 / A-605): re-drive events already on a
 * topic back onto the SAME topic from its earliest offset, filtered by
 * envelope occurred_at >= --replay.from. Consumers see them again as normal
 * deliveries; their event_id dedup makes replay safe — proven by drill.
 * Run via: java -jar app.jar --spring.profiles.active=replay
 *          --replay.topic=trip.events --replay.from=<ISO instant>
 */
@Component
@Profile("replay")
public class Replayer implements ApplicationRunner {

  private static final Logger log = LoggerFactory.getLogger(Replayer.class);

  private final KafkaTemplate<String, String> kafka;
  private final String bootstrapServers;

  public Replayer(KafkaTemplate<String, String> kafka,
      @Value("${spring.kafka.bootstrap-servers}") String bootstrapServers) {
    this.kafka = kafka;
    this.bootstrapServers = bootstrapServers;
  }

  @Override
  public void run(ApplicationArguments args) throws Exception {
    String topic = required(args, "replay.topic");
    Instant from = Instant.parse(required(args, "replay.from"));

    int scanned = 0;
    int republished = 0;
    try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(Map.of(
        ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers,
        ConsumerConfig.GROUP_ID_CONFIG, "replay-cli-" + java.util.UUID.randomUUID(),
        ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName(),
        ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName(),
        ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, true,
        ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest"))) {
      var parts = consumer.partitionsFor(topic, Duration.ofSeconds(15));
      for (var pi : parts) {
        consumer.assign(java.util.List.of(new TopicPartition(topic, pi.partition())));
        consumer.seekToBeginning(java.util.List.of(new TopicPartition(topic, pi.partition())));
      }
      var deadline = Instant.now().plusSeconds(60);
      while (Instant.now().isBefore(deadline)) {
        var records = consumer.poll(Duration.ofMillis(500));
        if (records.isEmpty() && scanned > 0) {
          break; // reached end of log after first data
        }
        for (var r : records) {
          scanned++;
          JsonNode node = new com.fasterxml.jackson.databind.ObjectMapper().readTree(r.value());
          Instant occurredAt = Instant.parse(node.get("occurred_at").asText());
          if (!occurredAt.isBefore(from)) {
            // SAME envelope (same event_id) — consumer dedup is what makes this safe
            kafka.send(topic, r.key(), r.value()).get();
            republished++;
          }
        }
      }
    }
    log.info("[replay] topic={} from={} scanned={} republished={}",
        topic, from, scanned, republished);
    System.out.println("[replay] done scanned=" + scanned + " republished=" + republished);
    System.exit(0);
  }

  private static String required(ApplicationArguments args, String name) {
    if (args.containsOption(name) && !args.getOptionValues(name).isEmpty()) {
      return args.getOptionValues(name).get(0);
    }
    throw new IllegalArgumentException("--" + name + " is required");
  }
}
