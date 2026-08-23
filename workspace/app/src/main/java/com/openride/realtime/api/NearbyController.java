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

    List<NearbyDriver> out = new ArrayList<>();
    long now = System.currentTimeMillis();
    if (results != null) {
      for (var r : results) {
        UUID driverId = UUID.fromString(r.getContent().getName());
        Map<String, String> pos = store.readHash(driverId); // null ⇒ TTL-expired ghost
        if (pos == null) continue;
        if (!"1".equals(pos.get("avail"))) continue; // available drivers only
        long lastSeen = Long.parseLong(pos.get("ts"));
        out.add(new NearbyDriver(driverId.toString(),
            Double.parseDouble(pos.get("lat")), Double.parseDouble(pos.get("lng")),
            pos.getOrDefault("type", ""), Math.max(0, now - lastSeen)));
        if (out.size() >= limit) break;
      }
    }
    readLatency.record(System.nanoTime() - t0, TimeUnit.NANOSECONDS);
    return out;
  }
}
