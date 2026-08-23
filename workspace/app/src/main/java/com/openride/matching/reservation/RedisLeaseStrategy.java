package com.openride.matching.reservation;

import java.time.Duration;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * S3 — Redis lease: SET NX PX acquires a short-lived lease in hot state, then
 * the win is confirmed into Postgres with the same CAS as S1. If the DB confirm
 * fails (divergence), the lease is released immediately so another worker can
 * take the driver. Abandoned leases expire server-side within TTL (drill a).
 */
@Component
@ConditionalOnProperty(name = "matching.strategy", havingValue = "S3")
public class RedisLeaseStrategy implements ReservationStrategy {

  static final String LEASE_PREFIX = "reserve:";

  private final StringRedisTemplate redis;
  private final JdbcTemplate jdbc;
  private final long leaseMillis;

  public RedisLeaseStrategy(StringRedisTemplate redis, JdbcTemplate jdbc,
      @Value("${matching.lease-millis:15000}") long leaseMillis) {
    this.redis = redis;
    this.jdbc = jdbc;
    this.leaseMillis = leaseMillis;
  }

  @Override
  public String id() {
    return "S3";
  }

  @Override
  public boolean reserve(UUID driverId, UUID tripId) {
    Boolean acquired = redis.opsForValue().setIfAbsent(
        LEASE_PREFIX + driverId, tripId.toString(), Duration.ofMillis(leaseMillis));
    if (!Boolean.TRUE.equals(acquired)) {
      return false; // lease held by someone else
    }
    // confirm into DB (system of record)
    int updated = jdbc.update(
        "UPDATE drivers SET status = 'RESERVED', reserved_trip_id = ? "
            + "WHERE id = ? AND status = 'AVAILABLE'",
        tripId, driverId);
    if (updated != 1) {
      redis.delete(LEASE_PREFIX + driverId); // diverged: give the lease back
      return false;
    }
    return true;
  }

  @Override
  public void release(UUID driverId, UUID tripId) {
    jdbc.update(
        "UPDATE drivers SET status = 'AVAILABLE', version = version + 1, reserved_trip_id = NULL "
            + "WHERE id = ? AND reserved_trip_id = ?",
        driverId, tripId);
    String holder = redis.opsForValue().get(LEASE_PREFIX + driverId);
    if (holder == null || holder.equals(tripId.toString())) {
      redis.delete(LEASE_PREFIX + driverId);
    }
  }
  @Override
  public void confirmAssignment(UUID driverId, UUID tripId) {
    jdbc.update(
        "UPDATE drivers SET status = 'ON_TRIP', reserved_trip_id = NULL "
            + "WHERE id = ? AND reserved_trip_id = ?",
        driverId, tripId);
    String holder = redis.opsForValue().get(LEASE_PREFIX + driverId);
    if (holder == null || holder.equals(tripId.toString())) {
      redis.delete(LEASE_PREFIX + driverId);
    }
  }
}
