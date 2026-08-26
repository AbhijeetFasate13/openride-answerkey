package com.openride.common.events;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Polling relay (guide 070 §3): claims a pending batch FOR UPDATE SKIP LOCKED
 * inside one tx, publishes each envelope, marks published_at after broker ack,
 * commits. Crash between ack and mark ⇒ redelivery — the accepted at-least-once.
 * Two instances race safely on disjoint locked batches (gate 5).
 */
@Component
@ConditionalOnProperty(value = "events.publish-enabled", havingValue = "true",
    matchIfMissing = true)
public class OutboxRelay {

  private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
  public static final String BOUNDARY_POST_CLAIM = "post-claim-pre-publish";
  public static final String BOUNDARY_POST_ACK_PRE_MARK = "post-ack-pre-mark";

  // F-070-06 follow-up: strong refs so Micrometer's weak-ref gauge overload
  // can't GC the backing value (same defect class as the recon gauges).
  private static final Map<String, AtomicLong> STRONG_GAUGES = new ConcurrentHashMap<>();

  private final JdbcTemplate jdbc;
  private final TransactionTemplate tx;
  private final EventPublisher publisher;
  private final FaultInjector fsi;
  private final MeterRegistry registry;
  private final int batchSize;

  public OutboxRelay(@org.springframework.beans.factory.annotation.Qualifier("rawJdbcTemplate") JdbcTemplate jdbc, TransactionTemplate tx, EventPublisher publisher,
      FaultInjector fsi, MeterRegistry registry,
      @Value("${outbox.batch-size:200}") int batchSize) {
    this.jdbc = jdbc;
    this.tx = tx;
    this.publisher = publisher;
    this.fsi = fsi;
    this.registry = registry;
    this.batchSize = batchSize;
  }

  @Scheduled(fixedDelayString = "${outbox.poll-interval-ms:200}")
  public void poll() {
    Integer claimed = tx.execute(status -> claimAndPublish());
    if (claimed != null && claimed > 0) {
      STRONG_GAUGES.computeIfAbsent("relay_batch_size",
          name -> registry.gauge(name, new AtomicLong())).set(claimed);
    }
  }

  /** Guide 090 (A-898): route by event_type prefix across contracted topics. */
  static String topicFor(String eventType) {
    if (eventType.startsWith("driver.")) return "driver.events";
    if (eventType.startsWith("payment.")) return "payment.events";
    return "trip.events";
  }

  /** @return number of events published in this cycle. Runs in ONE tx. */
  private int claimAndPublish() {
    List<Map<String, Object>> batch = jdbc.queryForList(
        "SELECT id, aggregate_id, event_type, payload FROM outbox_events "
            + "WHERE published_at IS NULL "
            + "ORDER BY created_at LIMIT ? FOR UPDATE SKIP LOCKED",
        Math.max(1, batchSize));
    int published = 0;
    for (Map<String, Object> row : batch) {
      fsi.boundary(BOUNDARY_POST_CLAIM);
      try {
        publisher.publish(topicFor(row.get("event_type").toString()),
            row.get("aggregate_id").toString(),
            new com.fasterxml.jackson.databind.ObjectMapper().readValue(
                row.get("payload").toString(), EventEnvelope.class));
      } catch (IllegalStateException e) {
        // publish failed: leave unpublished; next poll retries (at-least-once)
        continue;
      } catch (Exception e) {
        log.warn("[relay] malformed outbox row {}: {}", row.get("id"), e.toString());
        continue;
      }
      fsi.boundary(BOUNDARY_POST_ACK_PRE_MARK);
      jdbc.update("UPDATE outbox_events SET published_at = now() WHERE id = ?",
          UUID.fromString(row.get("id").toString()));
      published++;
    }
    return published;
  }
}
