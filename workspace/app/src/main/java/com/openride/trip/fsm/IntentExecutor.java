package com.openride.trip.fsm;

import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Guide 050 intent machinery — legacy scope only (A-701): the g050
 * NOTIFICATION effect and its drills still assert on pending_intents/
 * intent_effects. Guide 060's PUBLISH_TRIP_EVENT kind migrated onto the
 * transactional outbox in guide 070; full intent retirement is deferred debt.
 */
@Service
public class IntentExecutor {

  private final JdbcTemplate jdbc;
  private final TransactionTemplate tx;
  private final long pauseMs;

  public IntentExecutor(JdbcTemplate jdbc, TransactionTemplate tx,
      @Value("${fsm.intent-pause-ms:0}") long pauseMs) {
    this.jdbc = jdbc;
    this.tx = tx;
    this.pauseMs = pauseMs;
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
    System.out.println("[intent] notification effect: " + payload);
  }
}
