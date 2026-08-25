package com.openride.common.events;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Outbox writer (guide 070 §3): MUST be called inside the business
 * transaction — the row commits atomically with the state change it
 * announces. Relay owns everything after that.
 */
@Component
public class OutboxWriter {

  private final JdbcTemplate jdbc;

  public OutboxWriter(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public void insert(EventEnvelope envelope, String aggregateKey) {
    jdbc.update(
        "INSERT INTO outbox_events (id, aggregate_id, event_type, payload) "
            + "VALUES (?, ?, ?, ?::jsonb)",
        envelope.eventId(), aggregateKey, envelope.eventType(), envelope.toJson());
  }

  public void insert(UUID eventId, String aggregateKey, String eventType, String envelopeJson) {
    jdbc.update(
        "INSERT INTO outbox_events (id, aggregate_id, event_type, payload) "
            + "VALUES (?, ?, ?, ?::jsonb)",
        eventId, aggregateKey, eventType, envelopeJson);
  }
}
