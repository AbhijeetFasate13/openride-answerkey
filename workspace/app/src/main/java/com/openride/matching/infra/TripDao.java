package com.openride.matching.infra;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** JDBC access for the minimal trips lifecycle table. */
@Component
public class TripDao {

  private final JdbcTemplate jdbc;

  public TripDao(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public boolean riderExists(UUID riderId) {
    Integer n = jdbc.queryForObject(
        "SELECT count(*) FROM users WHERE id = ?", Integer.class, riderId);
    return n != null && n > 0;
  }

  public void insertMatched(UUID id, UUID riderId, double pickupLat, double pickupLng,
      double dropoffLat, double dropoffLng, String vehicleType) {
    jdbc.update(
        "INSERT INTO trips (id, rider_id, pickup_lat, pickup_lng, dropoff_lat, dropoff_lng, "
            + "vehicle_type, status) VALUES (?, ?, ?, ?, ?, ?, ?, 'MATCHING')",
        id, riderId, pickupLat, pickupLng, dropoffLat, dropoffLng, vehicleType);
  }

  public record TripRow(UUID id, UUID riderId, String status, UUID driverId,
      UUID offeredDriverId, Instant offerExpiresAt, String vehicleType,
      double pickupLat, double pickupLng, double dropoffLat, double dropoffLng) {}

  private static final String SELECT =
      "SELECT id, rider_id, status, driver_id, offered_driver_id, offer_expires_at, "
          + "vehicle_type, pickup_lat, pickup_lng, dropoff_lat, dropoff_lng FROM trips WHERE id = ?";

  public Optional<TripRow> find(UUID id) {
    List<TripRow> rows = jdbc.query(SELECT, (rs, i) -> new TripRow(
        UUID.fromString(rs.getString("id")),
        UUID.fromString(rs.getString("rider_id")),
        rs.getString("status"),
        nullableUuid(rs, "driver_id"),
        nullableUuid(rs, "offered_driver_id"),
        toInstant(rs.getTimestamp("offer_expires_at")),
        rs.getString("vehicle_type"),
        rs.getDouble("pickup_lat"), rs.getDouble("pickup_lng"),
        rs.getDouble("dropoff_lat"), rs.getDouble("dropoff_lng")), id);
    return rows.stream().findFirst();
  }

  /** Set the current offer; returns false if trip left MATCHING meanwhile. */
  public boolean setOffer(UUID tripId, UUID driverId, Instant expiresAt) {
    return jdbc.update(
        "UPDATE trips SET offered_driver_id = ?, offer_expires_at = ? "
            + "WHERE id = ? AND status = 'MATCHING'",
        driverId, Timestamp.from(expiresAt), tripId) == 1;
  }

  /** Accept: only if this driver still holds the current unexpired offer. */
  public boolean acceptIfOffered(UUID tripId, UUID driverId) {
    return jdbc.update(
        "UPDATE trips SET status = 'ASSIGNED', driver_id = ?, assigned_at = now(), "
            + "offered_driver_id = NULL, offer_expires_at = NULL "
            + "WHERE id = ? AND status = 'MATCHING' AND offered_driver_id = ? "
            + "AND offer_expires_at > now()",
        driverId, tripId, driverId) == 1;
  }

  public int expireIfStaleOffer(UUID tripId) {
    return jdbc.update(
        "UPDATE trips SET status = 'EXPIRED', offered_driver_id = NULL, offer_expires_at = NULL "
            + "WHERE id = ? AND status = 'MATCHING' "
            + "AND (offer_expires_at IS NULL OR offer_expires_at <= now())",
        tripId);
  }

  public List<UUID> staleOfferTripIds(int limit) {
    return jdbc.queryForList(
        "SELECT id FROM trips WHERE status = 'MATCHING' AND offer_expires_at <= now() LIMIT ?",
        UUID.class, limit);
  }

  public List<Map<String, Object>> ratingsFor(List<UUID> ids) {
    if (ids.isEmpty()) return List.of();
    var placeholders = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
    return jdbc.queryForList(
        "SELECT id, rating FROM drivers WHERE id IN (" + placeholders + ")", ids.toArray());
  }

  private static UUID nullableUuid(java.sql.ResultSet rs, String col) throws java.sql.SQLException {
    String s = rs.getString(col);
    return s == null ? null : UUID.fromString(s);
  }

  private static Instant toInstant(Timestamp ts) {
    return ts == null ? null : ts.toInstant();
  }
}
