package com.openride.notify;

import static org.assertj.core.api.Assertions.assertThat;

import com.openride.common.events.Envelopes;
import com.openride.common.events.EventEnvelope;
import com.openride.common.events.KafkaIntegrationTest;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;

/**
 * Guide 070 task 4 check: force-redeliver the SAME event 100× → exactly one
 * notification row, one inbox row (E-1).
 */
public class InboxRedeliverIT extends KafkaIntegrationTest {

  @Autowired KafkaTemplate<String, String> kafkaTemplate;
  @Autowired JdbcTemplate jdbc;

  @Test
  void hundredRedeliveriesProduceExactlyOneEffect() throws Exception {
    UUID trip = UUID.randomUUID();
    EventEnvelope env = Envelopes.create("trip.driver_assigned", "trip_" + trip, Map.of());
    String body = env.toJson();
    for (int i = 0; i < 100; i++) {
      kafkaTemplate.send("trip.events", env.aggregateId(), body).get();
    }

    Awaitility.await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
      Integer inbox = jdbc.queryForObject(
          "SELECT count(*) FROM processed_events WHERE event_id = ?",
          Integer.class, env.eventId().toString());
      assertThat(inbox).isEqualTo(1);
    });
    Integer effects = jdbc.queryForObject(
        "SELECT count(*) FROM notifications WHERE event_id = ?",
        Integer.class, env.eventId());
    assertThat(effects).isEqualTo(1);
  }

  @Test
  void staleCancelledAfterCompletedIsIgnored() throws Exception {
    UUID trip = UUID.randomUUID();
    EventEnvelope done = Envelopes.create("trip.completed", "trip_" + trip, Map.of());
    kafkaTemplate.send("trip.events", done.aggregateId(), done.toJson()).get();

    Awaitility.await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
      Integer inbox = jdbc.queryForObject(
          "SELECT count(*) FROM processed_events WHERE event_id = ?",
          Integer.class, done.eventId().toString());
      assertThat(inbox).isEqualTo(1);
    });

    // late cancelled — same trip, AFTER terminal state
    EventEnvelope cancelled = Envelopes.create("trip.cancelled", "trip_" + trip, Map.of());
    kafkaTemplate.send("trip.events", cancelled.aggregateId(), cancelled.toJson()).get();

    Awaitility.await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofMillis(500))
        .untilAsserted(() -> {
          Integer classified = jdbc.queryForObject(
              "SELECT count(*) FROM event_classification WHERE event_id = ? "
                  + "AND classification = 'IGNORED'",
              Integer.class, cancelled.eventId());
          assertThat(classified).isEqualTo(1);
        });
    // no effect row was written for the ignored event (cancelled has no
    // effect anyway — assert nothing new landed for this trip beyond completed)
    Integer rowsForTrip = jdbc.queryForObject(
        "SELECT count(*) FROM notifications WHERE trip_id = ?", Integer.class, trip);
    assertThat(rowsForTrip).isEqualTo(1);
  }
}
