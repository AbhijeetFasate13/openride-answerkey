package com.openride.notify;

import static org.assertj.core.api.Assertions.assertThat;

import com.openride.common.events.Envelopes;
import com.openride.common.events.EventEnvelope;
import com.openride.common.events.KafkaIntegrationTest;
import java.util.Map;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;

/**
 * Guide 060 task 4 check: the SAME envelope delivered twice collapses to
 * exactly one notifications row (idempotent insert by event_id).
 */
public class DuplicateDeliveryIT extends KafkaIntegrationTest {

  @Autowired KafkaTemplate<String, String> kafkaTemplate;
  @Autowired JdbcTemplate jdbc;

  @Test
  void duplicateDeliveryProducesExactlyOneRow() throws Exception {
    UUID trip = UUID.randomUUID();
    EventEnvelope env = Envelopes.create("trip.driver_assigned", "trip_" + trip, Map.of());
    String body = env.toJson();
    kafkaTemplate.send("trip.events", env.aggregateId(), body).get();
    kafkaTemplate.send("trip.events", env.aggregateId(), body).get(); // literal dup publish

    Awaitility.await().atMost(java.time.Duration.ofSeconds(60))
        .untilAsserted(() -> {
          Integer n = jdbc.queryForObject(
              "SELECT count(*) FROM notifications WHERE event_id = ?",
              Integer.class, env.eventId());
          assertThat(n).isEqualTo(1);
        });
  }
}
