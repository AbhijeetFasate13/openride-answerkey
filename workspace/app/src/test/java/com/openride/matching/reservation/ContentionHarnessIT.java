package com.openride.matching.reservation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.openride.common.AbstractIntegrationTest;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * THE core artifact (guide 040 task 7 / gate T-1): N=100 virtual riders all
 * targeting a pool of AVAILABLE drivers simultaneously; exactly-one-winner per
 * driver; losers receive a deterministic fast rejection. Each strategy runs 20×
 * (pool sizes cycle 1..5 across runs). Runs at the SERVICE layer per A-407 —
 * this harness is about reservation concurrency, not HTTP plumbing.
 */
public class ContentionHarnessIT extends AbstractIntegrationTest {

  // 100 concurrent riders must NOT queue on the connection pool — the gate
  // measures RESERVATION latency, not Hikari queueing (F-040-05 prep).
  @DynamicPropertySource
  static void harnessProps(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.hikari.maximum-pool-size", () -> "64");
    registry.add("spring.datasource.hikari.connection-timeout", () -> "5000");
  }

  private static final int RIDERS = 100;
  private static final int RUNS = 20;

  @Autowired JdbcTemplate jdbc;
  @Autowired ReservationStrategy strategy;

  final List<UUID> drivers = new ArrayList<>();

  @Autowired org.springframework.data.redis.core.StringRedisTemplate redisTemplate;

  @BeforeEach
  void seedDrivers() {
    jdbc.update("UPDATE drivers SET status='OFFLINE', reserved_trip_id=NULL");
    for (int i = 0; i < 5; i++) {
      UUID riderId = createRider("harness-" + UUID.randomUUID() + "@t.openride");
      jdbc.update(
          "INSERT INTO drivers (id, license_number, status) VALUES (?, ?, 'AVAILABLE')",
          riderId, "HAR-" + i);
      drivers.add(riderId);
    }
  }

  @AfterEach
  void cleanup() {
    for (UUID d : drivers) {
      jdbc.update("DELETE FROM vehicles WHERE driver_id=?", d);
      jdbc.update("DELETE FROM drivers WHERE id=?", d);
      jdbc.update("DELETE FROM users WHERE id=?", d);
    }
    drivers.clear();
  }

  record Attempt(UUID driverId, boolean won, long nanos) {}

  /** One run: poolSize drivers AVAILABLE, 100 riders fire simultaneously. */
  List<Attempt> runOnce(int poolSize) throws Exception {
    jdbc.update(
        "UPDATE drivers SET status='AVAILABLE', reserved_trip_id=NULL WHERE id IN ("
            + String.join(",", drivers.stream().map(d -> "'" + d + "'").toList()) + ")");
    redisCleanup();

    CountDownLatch start = new CountDownLatch(1);
    ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
    List<java.util.concurrent.Future<Attempt>> futures = new ArrayList<>();
    for (int r = 0; r < RIDERS; r++) {
      UUID driver = drivers.get(r % poolSize);
      UUID trip = UUID.randomUUID();
      futures.add(pool.submit(() -> {
        start.await();
        long t0 = System.nanoTime();
        boolean won = strategy.reserve(driver, trip);
        long nanos = System.nanoTime() - t0;
        if (nanos > 5_000_000_000L) {
          System.out.println("SLOW ATTEMPT " + strategy.id() + " "
              + nanos / 1_000_000 + "ms won=" + won);
        }
        return new Attempt(driver, won, nanos);
      }));
    }
    start.countDown();
    List<Attempt> attempts = new ArrayList<>();
    for (var f : futures) {
      attempts.add(f.get(120, TimeUnit.SECONDS));
    }
    pool.shutdown();
    return attempts;
  }

  void redisCleanup() {
    // clear S3 leases from prior runs so every run starts clean
    for (UUID d : drivers) {
      redisTemplate.delete("reserve:" + d);
    }
  }

  void assertExactlyOneWinnerPerDriver(List<Attempt> attempts, int poolSize) {
    var winsByDriver = new java.util.HashMap<UUID, Integer>();
    long maxLoserNanos = 0;
    int loserCount = 0;
    for (Attempt a : attempts) {
      if (a.won()) {
        winsByDriver.merge(a.driverId(), 1, Integer::sum);
      } else {
        maxLoserNanos = Math.max(maxLoserNanos, a.nanos());
        loserCount++;
      }
    }
    for (var e : winsByDriver.entrySet()) {
      assertThat(e.getValue()).as("driver %s won %d times — T-1 BROKEN", e.getKey(), e.getValue())
          .isEqualTo(1);
    }
    // DB truth agrees: RESERVED rows == winners
    Integer reserved = jdbc.queryForObject(
        "SELECT count(*) FROM drivers WHERE id IN (?,?,?,?,?) AND status='RESERVED'",
        Integer.class, drivers.get(0), drivers.get(1), drivers.get(2), drivers.get(3),
        drivers.get(4));
    assertThat(reserved).isEqualTo(winsByDriver.size());

    if (loserCount > 0) {
      assertTrue(maxLoserNanos < 100_000_000L,
          "loser rejection took " + maxLoserNanos / 1_000_000 + "ms (>100ms)");
    }
  }

  @SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "matching.strategy=S1")
  static class S1 extends ContentionHarnessIT {
    @Test
    void twentyRunsZeroDoubleAssignments() throws Exception {
      for (int run = 0; run < RUNS; run++) {
        assertExactlyOneWinnerPerDriver(runOnce(1 + (run % 5)), 1 + (run % 5));
      }
    }
  }

  @SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "matching.strategy=S2")
  static class S2 extends ContentionHarnessIT {
    @Test
    void twentyRunsZeroDoubleAssignments() throws Exception {
      for (int run = 0; run < RUNS; run++) {
        assertExactlyOneWinnerPerDriver(runOnce(1 + (run % 5)), 1 + (run % 5));
      }
    }
  }

  @SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "matching.strategy=S3")
  static class S3 extends ContentionHarnessIT {
    @Test
    void twentyRunsZeroDoubleAssignments() throws Exception {
      for (int run = 0; run < RUNS; run++) {
        assertExactlyOneWinnerPerDriver(runOnce(1 + (run % 5)), 1 + (run % 5));
      }
    }
  }

  @SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "matching.strategy=S4")
  static class S4 extends ContentionHarnessIT {
    @Test
    void twentyRunsZeroDoubleAssignments() throws Exception {
      for (int run = 0; run < RUNS; run++) {
        assertExactlyOneWinnerPerDriver(runOnce(1 + (run % 5)), 1 + (run % 5));
      }
    }
  }
}
