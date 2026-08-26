package com.openride.realtime.api;

import com.openride.realtime.infra.LocationStore;
import com.openride.resilience.Bulkheads;
import com.openride.resilience.PoolSaturatedException;
import com.openride.resilience.TimeoutExecutor;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Metrics;
import org.springframework.http.HttpStatus;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@RestController
public class NearbyController {

  public record NearbyDriver(String driver_id, double lat, double lng,
      String vehicle_type, long last_seen_ms_ago) {}

  private final LocationStore store;
  private final StringRedisTemplate redis;
  private final Timer readLatency;
  private final Bulkheads bulkheads;
  private final TimeoutExecutor timeouts = new TimeoutExecutor();
  private final long budgetMs;

  public NearbyController(LocationStore store, StringRedisTemplate redis,
      MeterRegistry registry, Bulkheads bulkheads,
      @Value("${resilience.timeout.nearby-ms:800}") long budgetMs) {
    this.store = store;
    this.redis = redis;
    this.bulkheads = bulkheads;
    this.budgetMs = budgetMs;
    this.readLatency = Timer.builder("nearby_read_latency_seconds")
        .register(registry);
  }

  @GetMapping("/api/v1/drivers/nearby")
  public List<NearbyDriver> nearby(
      @RequestParam double lat,
      @RequestParam double lng,
      @RequestParam(defaultValue = "2000") int radius_m,
      @RequestParam(defaultValue = "20") int limit) {
    long t0 = System.nanoTime();
    if (radius_m < 1) radius_m = 1;
    if (radius_m > 5000) radius_m = 5000;
    if (limit < 1) limit = 1;
    if (limit > 50) limit = 50;

    // Redis reads are a real dependency hop: run on the dispatch bulkhead
    // under the propagated deadline so a slow cache can't starve payments.
    final int fRadius = radius_m;
    final int fLimit = limit;
    GeoResults<RedisGeoCommands.GeoLocation<String>> results;
    try {
      results = timeouts.call(bulkheads.pool(Bulkheads.DISPATCH), "nearby-search",
          budgetMs,
          () -> redis.opsForGeo()
              .search(LocationStore.GEO_KEY,
                  GeoReference.fromCoordinate(new org.springframework.data.geo.Point(lng, lat)),
                  new Distance(fRadius, Metrics.NEUTRAL),
                  RedisGeoCommands.GeoSearchCommandArgs.newGeoSearchArgs()
                      .sortAscending()
                      .limit(fLimit * 3)));
    } catch (com.openride.resilience.PspCallTimeoutException | PoolSaturatedException
        | TimeoutExecutor.DeadlineExceededException e) {
      readLatency.record(System.nanoTime() - t0, TimeUnit.NANOSECONDS);
      throw new org.springframework.web.server.ResponseStatusException(
          HttpStatus.SERVICE_UNAVAILABLE, "nearby unavailable: " + e.getMessage());
    }

    List<UUID> candidateIds = new ArrayList<>();
    if (results != null) {
      for (var r : results) {
        try {
          candidateIds.add(UUID.fromString(r.getContent().getName()));
        } catch (IllegalArgumentException ignored) {
        }
      }
    }

    // one pipelined roundtrip for ALL candidates (F-030-06: no N+1)
    List<Object> hashes = redis.executePipelined(
        (org.springframework.data.redis.core.RedisCallback<Object>) conn -> {
          for (UUID id : candidateIds) {
            conn.hashCommands().hGetAll(("pos:" + id).getBytes(java.nio.charset.StandardCharsets.UTF_8));
          }
          return null;
        });

    List<NearbyDriver> out = new ArrayList<>();
    long now = System.currentTimeMillis();
    for (int i = 0; i < candidateIds.size() && out.size() < limit; i++) {
      @SuppressWarnings("unchecked")
      Map<Object, Object> pos = (Map<Object, Object>) hashes.get(i);
      if (pos == null || pos.isEmpty() || !pos.containsKey("ts")) continue; // TTL ghost
      if (!"1".equals(str(pos.get("avail")))) continue; // available drivers only
      UUID driverId = candidateIds.get(i);
      long lastSeen = Long.parseLong(str(pos.get("ts")));
      out.add(new NearbyDriver(driverId.toString(),
          Double.parseDouble(str(pos.get("lat"))),
          Double.parseDouble(str(pos.get("lng"))),
          str(pos.getOrDefault("type", "")), Math.max(0, now - lastSeen)));
    }
    readLatency.record(System.nanoTime() - t0, TimeUnit.NANOSECONDS);
    return out;
  }

  private static String str(Object o) {
    return o == null ? null : o.toString();
  }
}
