package com.openride.common.events;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Outbox cleanup (guide 070 task 8, A-708): relayed rows are deleted after
 * the retention window (contract default 24h; stability runs shorten it to
 * make deletion observable). Batched so cleanup never holds long locks.
 */
@Component
public class OutboxCleanupJob {

  private static final Logger log = LoggerFactory.getLogger(OutboxCleanupJob.class);

  private final JdbcTemplate jdbc;
  private final long retentionHours;

  public OutboxCleanupJob(@org.springframework.beans.factory.annotation.Qualifier("rawJdbcTemplate") JdbcTemplate jdbc,
      @Value("${outbox.retention-hours:24}") long retentionHours) {
    this.jdbc = jdbc;
    this.retentionHours = retentionHours;
  }

  @Scheduled(fixedDelayString = "${outbox.cleanup-interval-ms:60000}")
  public void cleanup() {
    try {
      int deleted = jdbc.update(
          "DELETE FROM outbox_events WHERE id IN ("
              + "SELECT id FROM outbox_events WHERE published_at IS NOT NULL "
              + "AND published_at < now() - make_interval(hours => ?::int) LIMIT 5000)",
          retentionHours);
      if (deleted > 0) {
        log.info("[outbox-cleanup] archived {} relayed rows (retention {}h)",
            deleted, retentionHours);
      }
    } catch (Exception e) {
      log.warn("[outbox-cleanup] failed: {}", e.toString());
    }
  }
}
