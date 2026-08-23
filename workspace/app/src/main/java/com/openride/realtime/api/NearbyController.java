package com.openride.realtime.api;

import com.openride.realtime.infra.LocationStore;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Metrics;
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

  public NearbyController(LocationStore store, StringRedisTemplate redis,
      MeterRegistry registry) {
    this.store = store;
    this.redis = redis;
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

    GeoResults<RedisGeoCommands.GeoLocation<String>> results = redis.opsForGeo()
        .search(LocationStore.GEO_KEY,
            GeoReference.fromCoordinate(new org.springframework.data.geo.Point(lng, lat)),
            new Distance(radius_m, Metrics.NEUTRAL),
            RedisGeoCommands.GeoSearchCommandArgs.newGeoSearchArgs()
                .sortAscending()
                .limit(limit * 3));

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
