package com.openride.observability;

import com.openride.common.AbstractIntegrationTest;
import com.openride.common.events.KafkaIntegrationTest;
import java.util.Properties;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Shared base: kafka container + tracing enabled with soft-fail exporter. */
public abstract class KafkaIntegrationTestBase extends KafkaIntegrationTest {

  @DynamicPropertySource
  static void tracingProps(DynamicPropertyRegistry r) {
    r.add("tracing.enabled", () -> "true");
    r.add("tracing.otlp-endpoint", () -> "http://127.0.0.1:14317");
  }

  static Properties consumerProps() {
    Properties p = new Properties();
    p.put("bootstrap.servers",
        KAFKA.getBootstrapServers().replace("PLAINTEXT://", "")
            .replaceFirst("localhost", "127.0.0.1"));
    p.put("group.id", "trace-it-" + System.currentTimeMillis());
    p.put("auto.offset.reset", "earliest");
    p.put("key.deserializer", "org.apache.kafka.common.serialization.StringDeserializer");
    p.put("value.deserializer", "org.apache.kafka.common.serialization.StringDeserializer");
    return p;
  }
}
