package com.openride.common.events;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Reconciliation job (guide 070 task 6, E-3): continuously compares the three
 * stores — outbox pending vs published vs consumer effects — and exposes
 * divergence classes as metrics. Zero divergence (beyond accepted duplicate
 * delivery) is the kill-the-relay campaign's success criterion.
 */
@Component
public class ReconciliationJob {

  private static final Logger log = LoggerFactory.getLogger(ReconciliationJob.class);

  private final JdbcTemplate jdbc;
  private final MeterRegistry registry;
  private final long stalePendingThresholdMs;

  /**
   * Strong references to every registered gauge value (F-070-06): Micrometer's
   * gauge(Number) overload keeps only a WEAK reference, so a gauge whose value
   * object is not strongly held reports NaN once GC collects it. The bean map
   * is the strong owner; ticks mutate these same instances.
   */
  private final Map<String, AtomicLong> gauges = new ConcurrentHashMap<>();

  public ReconciliationJob(@org.springframework.beans.factory.annotation.Qualifier("rawJdbcTemplate") JdbcTemplate jdbc, MeterRegistry registry,
      @Value("${outbox.stale-pending-ms:30000}") long stalePendingThresholdMs) {
    this.jdbc = jdbc;
    this.registry = registry;
    this.stalePendingThresholdMs = stalePendingThresholdMs;
    gauge("outbox_pending_total");
    gauge("relay_lag_seconds");
    gauge("reconciliation_missing_publish");
    gauge("reconciliation_unprocessed");
    gauge("reconciliation_duplicate_effect");
  }

  private AtomicLong gauge(String name) {
    return gauges.computeIfAbsent(name, n -> {
      AtomicLong value = new AtomicLong();
      registry.gauge(n, value);
      return value;
    });
  }

  @Scheduled(fixedDelayString = "${outbox.reconcile-interval-ms:5000}")
  public void reconcile() {
    try {
      Integer pending = jdbc.queryForObject(
          "SELECT count(*) FROM outbox_events WHERE published_at IS NULL", Integer.class);
      Long lagSeconds = jdbc.queryForObject(
          "SELECT coalesce(EXTRACT(EPOCH FROM max(now() - created_at)), 0) "
              + "FROM outbox_events WHERE published_at IS NULL",
          Long.class);
      gauge("outbox_pending_total").set(pending == null ? 0 : pending);
      gauge("relay_lag_seconds").set(lagSeconds == null ? 0 : lagSeconds);

      // MISSING_PUBLISH: pending rows older than threshold while relays run
      Integer missing = jdbc.queryForObject(
          "SELECT count(*) FROM outbox_events WHERE published_at IS NULL "
              + "AND created_at < now() - make_interval(secs => ?)",
          Integer.class, stalePendingThresholdMs / 1000.0);
      if (missing != null && missing > 0) {
        log.warn("[reconcile] MISSING_PUBLISH candidates: {} rows pending >{}ms",
            missing, stalePendingThresholdMs);
      }
      gauge("reconciliation_missing_publish").set(missing == null ? 0 : missing);

      // UNPROCESSED: lifecycle events published but never applied by notification
      Integer unprocessed = jdbc.queryForObject(
          "SELECT count(*) FROM outbox_events o WHERE o.published_at IS NOT NULL "
              + "AND o.event_type IN ('trip.driver_assigned','trip.started') "
              + "AND NOT EXISTS (SELECT 1 FROM processed_events p WHERE p.event_id = o.id::text)",
          Integer.class);
      gauge("reconciliation_unprocessed").set(unprocessed == null ? 0 : unprocessed);

      // DUPLICATE_EFFECT: inbox says one effect but notifications table disagrees
      Integer dupes = jdbc.queryForObject(
          "SELECT count(*) FROM ("
              + "SELECT p.event_id FROM processed_events p "
              + "JOIN notifications n ON n.event_id = p.event_id::uuid "
              + "GROUP BY p.event_id HAVING count(*) > 1) d",
          Integer.class);
      gauge("reconciliation_duplicate_effect").set(dupes == null ? 0 : dupes);

      if (unprocessed != null && unprocessed > 0 || dupes != null && dupes > 0) {
        log.warn("[reconcile] divergence: unprocessed={} duplicates={}", unprocessed, dupes);
      }
    } catch (Exception e) {
      log.debug("[reconcile] skipped: {}", e.toString());
    }
  }
}
