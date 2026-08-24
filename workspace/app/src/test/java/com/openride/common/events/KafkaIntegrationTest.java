package com.openride.common.events;

import com.openride.common.AbstractIntegrationTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.kafka.ConfluentKafkaContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Base for guide-060 ITs: shares the g050 Postgres container from
 * AbstractIntegrationTest and boots one KRaft broker (F-050-02 rule: pin the
 * mapped host to 127.0.0.1, never localhost).
 */
public abstract class KafkaIntegrationTest extends AbstractIntegrationTest {

  public static final ConfluentKafkaContainer KAFKA =
      new ConfluentKafkaContainer(DockerImageName.parse("confluentinc/cp-kafka:7.8.0"));

  static {
    KAFKA.start();
  }

  @DynamicPropertySource
  static void kafka(DynamicPropertyRegistry registry) {
    registry.add("spring.kafka.bootstrap-servers",
        () -> KAFKA.getBootstrapServers().replace("PLAINTEXT://", "")
            .replaceFirst("localhost", "127.0.0.1"));
    // undo the pom-wide brokerless defaults for Kafka-backed tests
    registry.add("events.publish-enabled", () -> "true");
  }
}
