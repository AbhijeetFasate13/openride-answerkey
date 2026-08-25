package com.openride.notify;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class NotificationDao {

  private final JdbcTemplate jdbc;

  public NotificationDao(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /** @return true if inserted, false when the event_id was already handled. */
  public boolean insert(UUID eventId, UUID tripId, String eventType) {
    return jdbc.update(
        "INSERT INTO notifications (event_id, trip_id, event_type) VALUES (?, ?, ?) "
            + "ON CONFLICT (event_id) DO NOTHING",
        eventId, tripId, eventType) == 1;
  }

  /** Most recent terminal lifecycle state persisted for this trip, or null. */
  public String lastTerminal(UUID tripId) {
    var rows = jdbc.queryForList(
        "SELECT event_type FROM notifications WHERE trip_id = ? AND event_type IN "
            + "('trip.completed','trip.cancelled') ORDER BY created_at DESC LIMIT 1",
        String.class, tripId);
    return rows.isEmpty() ? null : rows.get(0);
  }
}
