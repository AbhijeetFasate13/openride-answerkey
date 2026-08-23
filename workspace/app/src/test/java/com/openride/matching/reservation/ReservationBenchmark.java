package com.openride.matching.reservation;

import com.openride.common.AbstractIntegrationTest;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Guide 040 task 8: reservations/s per strategy at contention 1×/10×/100×
 * (A-408: contention = riders-per-driver ratio; 100 riders over 100/10/1
 * drivers). Run with -Dbench=true -Dit.test=ReservationBenchmark.
 * Prints a markdown table to stdout.
 */
@EnabledIfSystemProperty(named = "bench", matches = "true")
public class ReservationBenchmark extends AbstractIntegrationTest {

  private static final int RIDERS = 100;
  private static final int WARMUP = 2;
  private static final int ROUNDS = 5;

  @Autowired JdbcTemplate jdbc;
  @Autowired StringRedisTemplate redis;

  final List<UUID> drivers = new ArrayList<>();

  private void seed() {
    jdbc.update("UPDATE drivers SET status='OFFLINE', reserved_trip_id=NULL");
    for (int i = 0; i < RIDERS; i++) {
      UUID id = createRider("bench-" + UUID.randomUUID() + "@t.openride");
      jdbc.update("INSERT INTO drivers (id, license_number, status) VALUES (?, ?, 'AVAILABLE')",
          id, "BENCH-" + i);
      drivers.add(id);
    }
  }

  private void cleanupDrivers() {
    for (UUID d : drivers) {
      redis.delete("reserve:" + d);
      jdbc.update("DELETE FROM vehicles WHERE driver_id=?", d);
      jdbc.update("DELETE FROM drivers WHERE id=?", d);
      jdbc.update("DELETE FROM users WHERE id=?", d);
    }
    drivers.clear();
  }

  record Round(long wallNanos, long[] latencies) {}

  private Round fireTimed(ReservationStrategy strategy, int hotDrivers) throws Exception {
    jdbc.update("UPDATE drivers SET status='AVAILABLE', reserved_trip_id=NULL WHERE id IN "
        + "(SELECT id FROM drivers WHERE license_number LIKE 'BENCH-%')");
    for (int i = 0; i < hotDrivers; i++) {
      redis.delete("reserve:" + drivers.get(i)); // F-040-07: stale leases poison S3
    }
    record Attempt(boolean won, long nanos) {}
    CountDownLatch start = new CountDownLatch(1);
    ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
    List<Future<Attempt>> futures = new ArrayList<>();
    for (int r = 0; r < RIDERS; r++) {
      UUID driver = drivers.get(r % hotDrivers);
      UUID trip = UUID.randomUUID();
      futures.add(pool.submit(() -> {
        start.await();
        long t0 = System.nanoTime();
        boolean won = strategy.reserve(driver, trip);
        return new Attempt(won, System.nanoTime() - t0);
      }));
    }
    start.countDown();
    long tStart = System.nanoTime();
    long[] lats = new long[RIDERS];
    int w = 0;
    for (int i = 0; i < futures.size(); i++) {
      Attempt a = futures.get(i).get(60, TimeUnit.SECONDS);
      lats[i] = a.nanos();
      if (a.won()) w++;
    }
    long wall = System.nanoTime() - tStart;
    pool.shutdown();
    // outcome invariant: exactly min(RIDERS,hotDrivers) drivers end RESERVED
    Integer reservedNow = jdbc.queryForObject(
        "SELECT count(*) FROM drivers WHERE license_number LIKE 'BENCH-%' AND status='RESERVED'",
        Integer.class);
    if (reservedNow == null || reservedNow != Math.min(RIDERS, hotDrivers)) {
      throw new IllegalStateException("round invariant broken: RESERVED=" + reservedNow
          + " expected=" + Math.min(RIDERS, hotDrivers));
    }
    return new Round(wall, lats);
  }

  private static double p99(long[] xs) {
    long[] sorted = xs.clone();
    java.util.Arrays.sort(sorted);
    int idx = (int) Math.ceil(0.99 * sorted.length) - 1;
    return sorted[Math.max(0, idx)] / 1_000_000.0;
  }

  @Test
  void bench() throws Exception {
    seed();
    DbCasStrategy s1 = new DbCasStrategy(jdbc);
    OptimisticVersionStrategy s2 = new OptimisticVersionStrategy(jdbc);
    RedisLeaseStrategy s3 = new RedisLeaseStrategy(redis, jdbc,
        Long.parseLong(System.getProperty("matching.lease-millis", "15000")));
    PessimisticLockStrategy s4 = new PessimisticLockStrategy(jdbc);
    List<ReservationStrategy> strategies = List.of(s1, s2, s3, s4);

    StringBuilder md = new StringBuilder("""
        # Guide 040 reservation benchmark (task 8)

        100 concurrent virtual-thread riders; contention C× = riders-per-driver
        ratio (C=1 → 100 drivers, C=10 → 10, C=100 → 1). Median of %d measured
        rounds after %d warmups. p99 of individual reserve() call latency.
        Service-level measurement (A-407); Hikari pool sized to eliminate
        connection queueing (F-040-05).

        | Strategy | Contention | reserves/s | p99 ms | winners |
        |---|---|---|---|---|
        """.formatted(ROUNDS, WARMUP));

    for (ReservationStrategy strategy : strategies) {
      for (int c : new int[] {1, 10, 100}) {
        int hotDrivers = Math.max(1, RIDERS / c);
        for (int w = 0; w < WARMUP; w++) fireTimed(strategy, hotDrivers);
        double bestTps = 0, medP99 = 0;
        long winners = 0;
        List<Double> tps = new ArrayList<>(), p99s = new ArrayList<>();
        List<Long> winsPerRound = new ArrayList<>();
        for (int r = 0; r < ROUNDS; r++) {
          Round round = fireTimed(strategy, hotDrivers);
          tps.add(RIDERS / (round.wallNanos() / 1e9));
          p99s.add(p99(round.latencies()));
        }
        tps.sort(Double::compare);
        p99s.sort(Double::compare);
        bestTps = tps.get(tps.size() / 2);
        medP99 = p99s.get(p99s.size() / 2);

        // count winners once (state reset leaves RESERVED rows)
        Integer reserved = jdbc.queryForObject(
            "SELECT count(*) FROM drivers WHERE license_number LIKE 'BENCH-%' "
                + "AND status='RESERVED'", Integer.class);
        winners = reserved == null ? 0 : reserved;

        md.append("| ").append(strategy.id())
          .append(" | ").append(c).append("x")
          .append(" | ").append(String.format("%.0f", bestTps))
          .append(" | ").append(String.format("%.1f", medP99))
          .append(" | ").append(winners).append(" |\n");
      }
    }

    cleanupDrivers();
    System.out.println("\n===== BENCHMARK TABLE =====\n" + md + "===== END =====\n");
  }
}
