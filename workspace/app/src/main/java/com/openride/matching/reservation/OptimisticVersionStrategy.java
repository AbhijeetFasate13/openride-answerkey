package com.openride.matching.reservation;

import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * S2 — optimistic concurrency: read version, CAS on it, bounded retry.
 * Under heavy contention most attempts lose the race; the bounded retry keeps
 * worst-case latency finite (losers fail fast instead of starving).
 */
@Component
@ConditionalOnProperty(name = "matching.strategy", havingValue = "S2")
public class OptimisticVersionStrategy implements ReservationStrategy {

  static final int MAX_ATTEMPTS = 3;

  private final JdbcTemplate jdbc;

  public OptimisticVersionStrategy(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public String id() {
    return "S2";
  }

  @Override
  public boolean reserve(UUID driverId, UUID tripId) {
    for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
      List<Long> versions =
          jdbc.queryForList("SELECT version FROM drivers WHERE id = ?", Long.class, driverId);
      if (versions.isEmpty()) {
        return false; // unknown driver
      }
      long version = versions.get(0);

      int updated = jdbc.update(
          "UPDATE drivers SET status = 'RESERVED', reserved_trip_id = ?, version = version + 1 "
              + "WHERE id = ? AND version = ? AND status IN ('AVAILABLE')",
          tripId, driverId, version);
      if (updated == 1) {
        return true;
      }
      // lost the race or state changed — retry with fresh read, bounded
    }
    return false;
  }

  @Override
  public void release(UUID driverId, UUID tripId) {
    jdbc.update(
        "UPDATE drivers SET status = 'AVAILABLE', version = version + 1, reserved_trip_id = NULL "
            + "WHERE id = ? AND reserved_trip_id = ?",
        driverId, tripId);
  }

  @Override
  public void confirmAssignment(UUID driverId, UUID tripId) {
    jdbc.update(
        "UPDATE drivers SET status = 'ON_TRIP', reserved_trip_id = NULL "
            + "WHERE id = ? AND reserved_trip_id = ?",
        driverId, tripId);
  }
}
