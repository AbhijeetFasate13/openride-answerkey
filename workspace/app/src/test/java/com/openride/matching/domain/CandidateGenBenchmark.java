package com.openride.matching.domain;

import com.openride.common.AbstractIntegrationTest;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Guide 040 gate: candidate generation p99 ≤ 25ms against a realistic hot
 * pool (20k synthetic drivers, dense disc around the pickup). Run with
 * -Dbench=true -Dit.test=CandidateGenBenchmark. Uses the same seeding layout
 * as scripts/seed-hot.sh (written directly to Redis here).
 */
@EnabledIfSystemProperty(named = "bench", matches = "true")
public class CandidateGenBenchmark extends AbstractIntegrationTest {

  private static final int POOL = 20_000;
  private static final int WARMUP = 50;
  private static final int SAMPLES = 500;

  @Autowired CandidateGenerator generator;
  @Autowired StringRedisTemplate redis;

  @Test
  void candidateGenerationLatency() {
    // seed 20k pos hashes + geo members (dense disc ±0.011°), pipelined
    var conn = redis.executePipelined((org.springframework.data.redis.core.RedisCallback<Object>) c -> {
      for (int i = 1; i <= POOL; i++) {
        double frac = (i * 0.618033988749895) % 1.0;
        double ang = 2 * Math.PI * ((i * 0.7548776662466927) % 1.0);
        double r = 0.011 * Math.sqrt(frac);
        double lat = 12.9716 + r * Math.cos(ang);
        double lng = 77.5946 + r * Math.sin(ang) / 0.976;
        String id = String.format(Locale.ROOT, "%08d", i);
        byte[] key = ("pos:" + id).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        c.hashCommands().hSet(key, "ts".getBytes(), Long.toString(System.currentTimeMillis()).getBytes());
        c.hashCommands().hSet(key, "lat".getBytes(), Double.toString(lat).getBytes());
        c.hashCommands().hSet(key, "lng".getBytes(), Double.toString(lng).getBytes());
        c.hashCommands().hSet(key, "type".getBytes(), "CAR".getBytes());
        c.hashCommands().hSet(key, "avail".getBytes(), "1".getBytes());
        c.hashCommands().hSet(key, "rating".getBytes(),
            Double.toString(4.0 + (i % 21) * 0.05).getBytes());
        c.geoCommands().geoAdd("drivers:geo".getBytes(),
            new org.springframework.data.geo.Point(lng, lat),
            id.getBytes());
      }
      return null;
    });

    long[] latencies = new long[SAMPLES];
    for (int i = -WARMUP; i < SAMPLES; i++) {
      long t0 = System.nanoTime();
      var candidates = generator.generate(12.9716, 77.5946, "CAR");
      long nanos = System.nanoTime() - t0;
      if (candidates.isEmpty()) {
        throw new IllegalStateException("no candidates — hot state broken");
      }
      if (i >= 0) latencies[i] = nanos;
    }
    java.util.Arrays.sort(latencies);
    double p50 = latencies[SAMPLES / 2] / 1e6;
    double p99 = latencies[(int) Math.ceil(0.99 * SAMPLES) - 1] / 1e6;
    System.out.printf("%n===== CANDIDATE GEN =====%np50=%.2fms p99=%.2fms (pool %d, gate ≤25ms)%n%n",
        p50, p99, POOL);
  }

}
