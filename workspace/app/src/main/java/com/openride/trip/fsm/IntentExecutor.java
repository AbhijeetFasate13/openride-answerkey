package com.openride.trip.fsm;

import com.fasterxml.jackson.databind.JsonNode;
import com.openride.common.events.Envelopes;
import com.openride.common.events.EventEnvelope;
import com.openride.common.events.EventPublisher;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class IntentExecutor {

  private static final Logger log = LoggerFactory.getLogger(IntentExecutor.class);
  static final String TRIP_EVENTS_TOPIC = "trip.events";

  private final JdbcTemplate jdbc;
  private final TransactionTemplate tx;
  private final long pauseMs;
  private final EventPublisher publisher;
  private final boolean publishEnabled;

  public IntentExecutor(JdbcTemplate jdbc, TransactionTemplate tx,
      @Value("${fsm.intent-pause-ms:0}") long pauseMs,
      @Value("${events.publish-enabled:true}") boolean publishEnabled,
      org.springframework.beans.factory.ObjectProvider<EventPublisher> publisher) {
    this.jdbc = jdbc;
    this.tx = tx;
    this.pauseMs = pauseMs;
    this.publisher = publisher.getIfAvailable();
    this.publishEnabled = publishEnabled;
  }

  public void record(UUID tripId, String kind, String payload, String dedupKey) {
    jdbc.update(
        "INSERT INTO pending_intents (trip_id, kind, payload, dedup_key) VALUES (?, ?, ?, ?)",
        tripId, kind, payload, dedupKey);
  }

  public int executePendingForTrip(UUID tripId) {
    var ids = jdbc.queryForList(
        "SELECT id FROM pending_intents WHERE trip_id = ? AND done = FALSE", Long.class, tripId);
    int executed = 0;
    for (Long id : ids) executed += executeOne(id);
    return executed;
  }

  public int recoverAll() {
    var ids = jdbc.queryForList(
        "SELECT id FROM pending_intents WHERE done = FALSE ORDER BY id", Long.class);
    int executed = 0;
    for (Long id : ids) executed += executeOne(id);
    return executed;
  }

  private int executeOne(Long intentId) {
    var intent = jdbc.queryForMap(
        "SELECT id, trip_id, kind, payload, dedup_key FROM pending_intents WHERE id = ?", intentId);
    if (pauseMs > 0) {
      try {
        Thread.sleep(pauseMs);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
    boolean claimed = claim(intent.get("dedup_key").toString());
    if (claimed) performEffect(intent.get("kind").toString(), intent.get("payload").toString());
    tx.executeWithoutResult(s -> jdbc.update(
        "UPDATE pending_intents SET done = TRUE, executed_at = now() WHERE id = ?", intentId));
    return claimed ? 1 : 0;
  }

  private boolean claim(String dedupKey) {
    int inserted = tx.execute(s -> jdbc.update(
        "INSERT INTO intent_effects (dedup_key) VALUES (?) ON CONFLICT (dedup_key) DO NOTHING",
        dedupKey));
    return inserted == 1;
  }

  private void performEffect(String kind, String payload) {
    switch (kind) {
      case "NOTIFICATION" -> System.out.println("[intent] notification effect: " + payload);
      case "PUBLISH_TRIP_EVENT" -> {
        if (!publishEnabled) return; // F-060-14: test JVMs run brokerless
        publishTripEvent(payload);
      }
      default -> System.out.println("[intent] unknown-kind effect " + kind + ": " + payload);
    }
  }

  /**
   * Guide 060: intents execute as publishes. Payload carries event_type +
   * aggregate_id; envelope fields are minted here (event_id uuid-v7,
   * occurred_at, trace placeholder). If Kafka is unavailable the event is
   * lost after its once-only claim — that window is ADR-017's accepted gap.
   */
  private void publishTripEvent(String payload) {
    if (publisher == null) {
      log.warn("[events] no EventPublisher; dropping PUBLISH intent payload={}", payload);
      return;
    }
    try {
      JsonNode node = new com.fasterxml.jackson.databind.ObjectMapper().readTree(payload);
      String eventType = node.get("event_type").asText();
      String aggregateId = node.get("aggregate_id").asText();
      EventEnvelope env = Envelopes.create(eventType, aggregateId, Map.of());
      publisher.publish(TRIP_EVENTS_TOPIC, aggregateId, env);
    } catch (IllegalStateException e) {
      // already WARN-logged inside publisher; claim is spent (gap ADR-017)
    } catch (Exception e) {
      log.warn("[events] malformed PUBLISH intent payload={}: {}", payload, e.toString());
    }
  }
}
