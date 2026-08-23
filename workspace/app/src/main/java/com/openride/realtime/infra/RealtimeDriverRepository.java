package com.openride.realtime.infra;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Realtime's own narrow view of driver durable state (Postgres is truth for
 * availability). Deliberately separate from the driver module's repository.
 */
@Component
public class RealtimeDriverRepository {

  private final JdbcTemplate jdbc;

  public RealtimeDriverRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /** ONLINE → 'AVAILABLE', OFFLINE → 'OFFLINE' in the guide-010 status column. */
  public void updateStatus(UUID driverId, boolean online) {
    jdbc.update("UPDATE drivers SET status = ? WHERE id = ?",
        online ? "AVAILABLE" : "OFFLINE", driverId);
  }

  public boolean existsById(UUID driverId) {
    Boolean r = jdbc.queryForObject(
        "SELECT EXISTS(SELECT 1 FROM drivers WHERE id = ?)", Boolean.class, driverId);
    return r != null && r;
  }

  /** First registered vehicle type for the nearby response payload. */
  public Optional<String> firstVehicleType(UUID driverId) {
    List<String> types = jdbc.queryForList(
        "SELECT type FROM vehicles WHERE driver_id = ? ORDER BY created_at LIMIT 1",
        String.class, driverId);
    return types.isEmpty() ? Optional.empty() : Optional.of(types.get(0));
  }
}
