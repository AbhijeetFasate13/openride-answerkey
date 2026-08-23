package com.openride.matching.reservation;

import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * S1 — DB atomic CAS: single-statement compare-and-set on the status column.
 * The WHERE clause is the check; affected-rows is the answer.
 */
@Component
@ConditionalOnProperty(name = "matching.strategy", havingValue = "S1", matchIfMissing = true)
public class DbCasStrategy implements ReservationStrategy {

  private final JdbcTemplate jdbc;

  public DbCasStrategy(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public String id() {
    return "S1";
  }

  @Override
  public boolean reserve(UUID driverId, UUID tripId) {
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
