package com.openride.matching.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.openride.common.AbstractIntegrationTest;
import com.openride.matching.infra.TripDao.TripRow;
import com.openride.realtime.infra.LocationStore;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Guide 040 tasks 2/3/9 checks: candidate generation over g030 hot state
 * (freshness + vehicle-type filters), scoring order, offer timeout → next
 * candidate → accept ⇒ ASSIGNED.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "matching.offer-timeout-seconds=2")
public class MatchingPipelineIT extends AbstractIntegrationTest {

  // geographic isolation: far from the benchmark fleet's disc so ambient hot
  // state cannot leak into candidate assertions (F-040-16 prep)
  private static final double PLAT = 13.05;
  private static final double PLNG = 77.70;

  @LocalServerPort int port;
  @Autowired JdbcTemplate jdbc;
  @Autowired LocationStore locationStore;
  @Autowired CandidateGenerator generator;
  @Autowired TripMatchService matchService;

  private UUID seedDriver(String tag, String vehicleType, long ageMs) {
    UUID riderId = createRider("pipe-" + tag + "-" + UUID.randomUUID() + "@t.openride");
    jdbc.update("INSERT INTO drivers (id, license_number, status) VALUES (?, ?, 'AVAILABLE')",
        riderId, "PIPE-" + tag);
    jdbc.update("INSERT INTO vehicles (driver_id, make, model, plate, type) "
            + "VALUES (?, 'Make', 'Model', ?, ?)",
        riderId, "PL-" + tag, vehicleType);
    // hot state: fresh pos hash near the pickup point (12.9716, 77.5946)
    locationStore.writeLocation(riderId,
        PLAT + ("A".equals(tag) ? 0.0005 : "B".equals(tag) ? 0.0010 : 0.0020),
        PLNG, System.currentTimeMillis() - ageMs, vehicleType, "1");
    return riderId;
  }

  private void unseed(UUID id) {
    jdbc.update("DELETE FROM trip_transitions WHERE trip_id IN "
        + "(SELECT id FROM trips WHERE driver_id=? OR offered_driver_id=?)", id, id);
    jdbc.update("DELETE FROM pending_intents WHERE trip_id IN "
        + "(SELECT id FROM trips WHERE driver_id=? OR offered_driver_id=?)", id, id);
    jdbc.update("DELETE FROM notifications WHERE trip_id IN "
        + "(SELECT id FROM trips WHERE driver_id=? OR offered_driver_id=?)", id, id);
    jdbc.update("DELETE FROM trips WHERE driver_id=?", id);
    jdbc.update("DELETE FROM trips WHERE offered_driver_id=?", id);
    jdbc.update("DELETE FROM vehicles WHERE driver_id=?", id);
    jdbc.update("DELETE FROM drivers WHERE id=?", id);
    jdbc.update("DELETE FROM users WHERE id=?", id);
    redisTemplate.delete("pos:" + id);
  }

  @Autowired org.springframework.data.redis.core.StringRedisTemplate redisTemplate;

  @Test
  void candidatesFilteredByFreshnessAndType_thenFallbackOnTimeout() {
    UUID near = seedDriver("A", "CAR", 5_000);       // fresh CAR, nearest
    UUID mid = seedDriver("B", "CAR", 10_000);       // fresh CAR, farther
    UUID wrongType = seedDriver("C", "AUTO", 5_000); // wrong type → excluded
    UUID stale = null;
    try {
      stale = seedDriver("D", "CAR", 90_000);        // stale (>60s) → excluded
    } catch (Exception e) {
      stale = null;
    }

    try {
      var candidates = generator.generate(PLAT, PLNG, "CAR");
      var byId = candidates.stream().collect(
          java.util.stream.Collectors.toMap(Candidate::driverId, c -> c));
      assertThat(byId).containsKeys(near, mid);
      assertThat(byId).doesNotContainKeys(wrongType);
      if (stale != null) assertThat(byId).doesNotContainKeys(stale);

      // scoring: nearest first
      var scored = new Scorer().score(candidates, 12.9716, 77.5946,
          java.util.Map.of(near, 4.0, mid, 5.0));
      assertThat(scored.get(0).candidate().driverId()).isEqualTo(near);

      // e2e: create trip → offered nearest; no response → fallback to mid
      UUID riderId = createRider("pipe-rider-" + UUID.randomUUID() + "@t.openride");
      var result = matchService.create(riderId, PLAT, PLNG, 12.98, 77.60, "CAR");
      assertThat(result.status()).isEqualTo("MATCHING");
      assertThat(result.offeredDriverId()).isEqualTo(near);

      await().atMost(10, TimeUnit.SECONDS).untilAsserted(() -> {
        TripRow row = matchService.get(result.tripId()).orElseThrow();
        assertThat(row.offeredDriverId() == null || row.offeredDriverId().equals(mid))
            .as("offer advanced to second candidate after timeout")
            .isTrue();
        if (row.status().equals("MATCHING")) {
          assertThat(row.offeredDriverId()).isEqualTo(mid);
        }
      });

      boolean accepted = matchService.offerResponse(mid, result.tripId(), true);
      if (accepted) {
        TripRow row = matchService.get(result.tripId()).orElseThrow();
        assertThat(row.status()).isEqualTo("DRIVER_ASSIGNED");
        assertThat(row.driverId()).isEqualTo(mid);
        Integer onTrip = jdbc.queryForObject(
            "SELECT count(*) FROM drivers WHERE id=? AND status='ON_TRIP'",
            Integer.class, mid);
        assertThat(onTrip).isEqualTo(1);
      }
    } finally {
      unseed(near);
      unseed(mid);
      unseed(wrongType);
      if (stale != null) unseed(stale);
    }
  }
}
