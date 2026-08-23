package com.openride.realtime.infra;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import com.openride.realtime.RealtimeScripts;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Redis hot-state access for the realtime module: atomic monotonic location
 * writes (Lua), availability flag, and geo reads for the nearby path.
 */
@Component
public class LocationStore {

  public static final String GEO_KEY = "drivers:geo";
  static final String POS_PREFIX = "pos:";

  private final StringRedisTemplate redis;
  private final DefaultRedisScript<Long> locationWriteScript;
  private final long ttlSeconds;

  public LocationStore(StringRedisTemplate redis,
      @org.springframework.beans.factory.annotation.Value("${realtime.ttl-seconds:90}") long ttlSeconds) {
    this.redis = redis;
    this.ttlSeconds = ttlSeconds;
    this.locationWriteScript = new DefaultRedisScript<>(RealtimeScripts.LOCATION_WRITE, Long.class);
  }

  /** @return true if the frame was accepted (ts newer than stored). */
  public boolean writeLocation(UUID driverId, double lat, double lng, long ts,
      String vehicleType, String availability) {
    Long r = redis.execute(locationWriteScript,
        List.of(POS_PREFIX + driverId),
        Long.toString(ts),
        Double.toString(lat),
        Double.toString(lng),
        vehicleType == null ? "" : vehicleType,
        availability == null ? "" : availability,
        Long.toString(ttlSeconds * 1000),
        driverId.toString());
    return r != null && r == 1L;
  }

  public void setAvailability(UUID driverId, boolean online) {
    var key = POS_PREFIX + driverId;
    redis.opsForHash().put(key, "avail", online ? "1" : "0");
    redis.expire(key, Duration.ofSeconds(ttlSeconds));
  }

  public void setVehicleType(UUID driverId, String type) {
    var key = POS_PREFIX + driverId;
    redis.opsForHash().put(key, "type", type);
    redis.expire(key, Duration.ofSeconds(ttlSeconds));
  }

  /** Full pos hash for a driver, or null if absent/expired (TTL ghost). */
  public Map<String, String> readHash(UUID driverId) {
    Map<Object, Object> h = redis.opsForHash().entries(POS_PREFIX + driverId);
    if (h.isEmpty() || !h.containsKey("ts")) return null;
    var out = new java.util.HashMap<String, String>(h.size());
    h.forEach((k, v) -> out.put(k.toString(), v.toString()));
    return out;
  }
}
