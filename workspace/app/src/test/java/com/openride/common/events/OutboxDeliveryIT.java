package com.openride.common.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Guide 070 task 1 check: business commit lands the outbox row atomically;
 * a relay that only starts LATER delivers everything (zero-loss window
 * closure). The true SIGKILL matrix lives in drills-g070.sh.
 */
public class OutboxDeliveryIT extends KafkaIntegrationTest {

  @Autowired JdbcTemplate jdbc;
  @Autowired OutboxRelay relay;

  @Test
  void committedOutboxRowsDeliveredWhenRelayRunsLater() throws Exception {
    String agg = "trip_" + UUID.randomUUID();
    EventEnvelope env = Envelopes.create("trip.driver_assigned", agg, Map.of());
    // business tx equivalent: outbox row commits WITHOUT any relay running
    jdbc.update(
        "INSERT INTO outbox_events (id, aggregate_id, event_type, payload) "
            + "VALUES (?, ?, ?, ?::jsonb)",
        env.eventId(), agg, env.eventType(), env.toJson());

    Integer pendingBefore = jdbc.queryForObject(
        "SELECT count(*) FROM outbox_events WHERE id = ? AND published_at IS NULL",
        Integer.class, env.eventId());
    assertThat(pendingBefore).isEqualTo(1);

    // relay "starts later": explicit poll cycle delivers, marks, consumer applies
    await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
      relay.poll();
      Integer n = jdbc.queryForObject(
          "SELECT count(*) FROM notifications WHERE event_id = ?",
          Integer.class, env.eventId());
      assertThat(n).isEqualTo(1);
    });

    Integer published = jdbc.queryForObject(
        "SELECT count(*) FROM outbox_events WHERE id = ? AND published_at IS NOT NULL",
        Integer.class, env.eventId());
    assertThat(published).isEqualTo(1);
  }
}
