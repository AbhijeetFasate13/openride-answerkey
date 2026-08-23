package com.openride.common.cache;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

@Component
public class CommonRedisCache {

  private final StringRedisTemplate redis;
  private final ObjectMapper mapper = new ObjectMapper();
  private final MeterRegistry meters;

  public CommonRedisCache(StringRedisTemplate redis, MeterRegistry meters) {
    this.redis = redis;
    this.meters = meters;
  }

  public Duration withJitter(Duration base) {
    double factor = 1.0 + ThreadLocalRandom.current().nextDouble(-0.10, 0.10);
    return Duration.ofMillis((long) (base.toMillis() * factor));
  }

  public <T> T get(String key, Class<T> type, String cacheName) {
    try {
      String json = redis.opsForValue().get(key);
      if (json == null) {
        meters.counter("cache.miss", "cache", cacheName).increment();
        return null;
      }
      meters.counter("cache.hit", "cache", cacheName).increment();
      return mapper.readValue(json, type);
    } catch (Exception e) {
      meters.counter("cache.error", "cache", cacheName).increment();
      return null;
    }
  }

  public void put(String key, Object value, Duration ttlWithJitter, String cacheName) {
    try {
      redis.opsForValue().set(key, mapper.writeValueAsString(value), ttlWithJitter);
    } catch (Exception e) {
      meters.counter("cache.error", "cache", cacheName).increment();
    }
  }

  public boolean has(String key) {
    return Boolean.TRUE.equals(redis.hasKey(key));
  }

  public void putMarker(String key, Duration ttlWithJitter) {
    put(key, "1", ttlWithJitter, "negative");
  }

  public boolean hasMarker(String key) {
    return has(key);
  }

  public void evict(String... keys) {
    for (String k : keys) {
      redis.delete(k);
    }
  }
}
