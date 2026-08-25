package com.openride.common.events;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Guide 070 task 2 check: two relay instances racing over the same outbox —
 * SKIP LOCKED keeps claims disjoint; every event delivered exactly once after
 * dedup (no loss, no double effect).
 */
public class ConcurrentRelayIT extends KafkaIntegrationTest {

  @Autowired JdbcTemplate jdbc;
  @Autowired TransactionTemplate tx;
  @Autowired EventPublisher publisher;
  @Autowired FaultInjector fsi;
  @Autowired MeterRegistry registry;

  @Test
  void twoRelaysRaceWithoutLossOrDoubleEffect() throws Exception {
    OutboxRelay relayA = new OutboxRelay(jdbc, tx, publisher, fsi, registry, 200);
    OutboxRelay relayB = new OutboxRelay(jdbc, tx, publisher, fsi, registry, 200);

    int n = 50;
    var ids = new java.util.ArrayList<UUID>();
    for (int i = 0; i < n; i++) {
      String agg = "trip_" + UUID.randomUUID();
      EventEnvelope env = Envelopes.create("trip.driver_assigned", agg, Map.of());
      jdbc.update(
          "INSERT INTO outbox_events (id, aggregate_id, event_type, payload) "
              + "VALUES (?, ?, ?, ?::jsonb)",
          env.eventId(), agg, env.eventType(), env.toJson());
      ids.add(env.eventId());
    }

    ExecutorService pool = Executors.newFixedThreadPool(2);
    var done = new CountDownLatch(2);
    pool.submit(() -> { runRaces(relayA); done.countDown(); });
    pool.submit(() -> { runRaces(relayB); done.countDown(); });
    assertThat(done.await(120, TimeUnit.SECONDS)).isTrue();
    pool.shutdownNow();

    Awaitility.await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofMillis(500))
        .untilAsserted(() -> {
          Integer applied = jdbc.queryForObject(
              "SELECT count(*) FROM notifications WHERE event_id IN (" + idList(ids) + ")",
              Integer.class);
          assertThat(applied).isEqualTo(n);
        });

    for (UUID id : ids) {
      Integer rows = jdbc.queryForObject(
          "SELECT count(*) FROM notifications WHERE event_id = ?", Integer.class, id);
      assertThat(rows).as("exactly one effect for %s", id).isEqualTo(1);
    }
    Integer allPublished = jdbc.queryForObject(
        "SELECT count(*) FROM outbox_events WHERE published_at IS NULL AND id IN ("
            + idList(ids) + ")",
        Integer.class);
    assertThat(allPublished).isZero();
  }

  private static String idList(java.util.List<UUID> ids) {
    var sb = new StringBuilder();
    for (int i = 0; i < ids.size(); i++) {
      if (i > 0) sb.append(',');
      sb.append("'").append(ids.get(i)).append("'");
    }
    return sb.toString();
  }

  private void runRaces(OutboxRelay relay) {
    try {
      for (int i = 0; i < 25; i++) {
        relay.poll();
        Thread.sleep(5);
      }
    } catch (InterruptedException ignored) {
    }
  }
}
