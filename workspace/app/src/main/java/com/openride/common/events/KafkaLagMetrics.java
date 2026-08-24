package com.openride.common.events;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/**
 * Consumer-lag visibility (guide 060 task 5): gauge
 * kafka_consumer_lag{topic,partition,group} refreshed every N seconds.
 */
@Component
public class KafkaLagMetrics {

  private final KafkaAdmin admin;
  private final String bootstrapServers;
  private final String group;
  private final long periodMs;
  private final ScheduledExecutorService exec =
      Executors.newSingleThreadScheduledExecutor(r -> {
        var t = new Thread(r, "kafka-lag-metrics");
        t.setDaemon(true);
        return t;
      });

  public KafkaLagMetrics(io.micrometer.core.instrument.MeterRegistry registry,
      KafkaAdmin admin,
      @Value("${spring.kafka.bootstrap-servers:127.0.0.1:9092}") String bootstrapServers,
      @Value("${events.notification-group:notification}") String group,
      @Value("${events.lag-refresh-ms:10000}") long periodMs) {
    this.registry = registry;
    this.admin = admin;
    this.bootstrapServers = bootstrapServers;
    this.group = group;
    this.periodMs = periodMs;
    exec.scheduleWithFixedDelay(this::refresh, periodMs, periodMs, TimeUnit.MILLISECONDS);
  }

  private final io.micrometer.core.instrument.MeterRegistry registry;

  void refresh() {
    try {
      Map<TopicPartition, OffsetAndMetadata> committed;
      try (org.apache.kafka.clients.admin.Admin a =
          org.apache.kafka.clients.admin.Admin.create(
              Map.of("bootstrap.servers", bootstrapServers))) {
        committed = a.listConsumerGroupOffsets(group)
            .partitionsToOffsetAndMetadata().get(5, TimeUnit.SECONDS);
      }
      if (committed.isEmpty()) {
        return;
      }
      Map<TopicPartition, Long> ends;
      try (KafkaConsumer<String, String> c = new KafkaConsumer<>(Map.of(
          "bootstrap.servers", bootstrapServers,
          "key.deserializer", StringDeserializer.class.getName(),
          "value.deserializer", StringDeserializer.class.getName(),
          "group.id", "lag-probe"))) {
        ends = c.endOffsets(committed.keySet(), Duration.ofSeconds(5));
      }
      for (var e : committed.entrySet()) {
        long lag = ends.getOrDefault(e.getKey(), e.getValue().offset()) - e.getValue().offset();
        gauge(e.getKey(), lag);
      }
    } catch (Exception ignored) {
      // broker down / rebalancing: keep last values, retry next period
    }
  }

  private final Map<String, AtomicLong> gauges = new HashMap<>();

  private void gauge(TopicPartition tp, long lag) {
    var key = tp.topic() + "-" + tp.partition() + "-" + group;
    AtomicLong value = gauges.computeIfAbsent(key, k -> {
      AtomicLong al = new AtomicLong(0);
      io.micrometer.core.instrument.Gauge
          .builder("kafka.consumer.lag", al, AtomicLong::doubleValue)
          .tag("topic", tp.topic())
          .tag("partition", String.valueOf(tp.partition()))
          .tag("group", group)
          .register(registry);
      return al;
    });
    value.set(lag);
  }
}
