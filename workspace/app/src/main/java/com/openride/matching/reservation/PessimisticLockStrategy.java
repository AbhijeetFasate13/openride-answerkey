package com.openride.matching.reservation;

import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * S4 — pessimistic: SELECT ... FOR UPDATE takes the row lock FIRST, then the
 * decision is race-free inside the same transaction. Locks are held only for
 * the transaction's duration (microseconds here) — the "slowest but simplest
 * to reason about" candidate.
 */
@Component
@ConditionalOnProperty(name = "matching.strategy", havingValue = "S4")
public class PessimisticLockStrategy implements ReservationStrategy {

  private final JdbcTemplate jdbc;

  public PessimisticLockStrategy(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public String id() {
    return "S4";
  }

  @Override
  @Transactional
  public boolean reserve(UUID driverId, UUID tripId) {
    List<UUID> ids = jdbc.queryForList(
        "SELECT id FROM drivers WHERE id = ? FOR UPDATE", UUID.class, driverId);
    if (ids.isEmpty()) {
      return false;
    }
    int updated = jdbc.update(
        "UPDATE drivers SET status = 'RESERVED', reserved_trip_id = ? "
            + "WHERE id = ? AND status = 'AVAILABLE'",
        tripId, driverId);
    return updated == 1;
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
