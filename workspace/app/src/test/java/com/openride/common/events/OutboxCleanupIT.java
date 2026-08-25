package com.openride.common.events;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Guide 070 task 8 check: relayed rows are deleted after retention
 * (A-708: short retention makes deletion observable); pending rows survive.
 */
public class OutboxCleanupIT extends com.openride.common.AbstractIntegrationTest {

  @Autowired JdbcTemplate jdbc;

  @Test
  void relayedRowsDeletedAfterRetentionPendingSurvive() throws Exception {
    // published long ago (beyond 1h test retention)
    UUID old = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO outbox_events (id, aggregate_id, event_type, payload, created_at, "
            + "published_at) VALUES (?, 'trip_x', 'trip.completed', ?::jsonb, "
            + "now() - interval '2 hours', now() - interval '90 minutes')",
        old, envelopeJson(old));
    // published recently — must survive
    UUID fresh = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO outbox_events (id, aggregate_id, event_type, payload, published_at) "
            + "VALUES (?, 'trip_y', 'trip.completed', ?::jsonb, now())",
        fresh, envelopeJson(fresh));
    // never published — must survive regardless of age
    UUID pending = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO outbox_events (id, aggregate_id, event_type, payload, created_at) "
            + "VALUES (?, 'trip_z', 'trip.completed', ?::jsonb, now() - interval '2 hours')",
        pending, envelopeJson(pending));

    new OutboxCleanupJob(jdbc, 1).cleanup(); // retention = 1 hour

    assertThat(jdbc.queryForObject(
        "SELECT count(*) FROM outbox_events WHERE id = ?", Integer.class, old)).isZero();
    assertThat(jdbc.queryForObject(
        "SELECT count(*) FROM outbox_events WHERE id = ?", Integer.class, fresh)).isEqualTo(1);
    assertThat(jdbc.queryForObject(
        "SELECT count(*) FROM outbox_events WHERE id = ?", Integer.class, pending)).isEqualTo(1);
  }

  private String envelopeJson(UUID eventId) {
    return Envelopes.create("trip.completed", "trip_x", Map.of())
        .toJson();
  }
}
