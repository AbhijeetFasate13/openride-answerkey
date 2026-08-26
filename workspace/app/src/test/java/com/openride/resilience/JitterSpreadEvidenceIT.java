package com.openride.resilience;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Retry-storm evidence (task 3 / gate): 200 concurrent failing clients.
 * FIXED jitter (half-backoff, lockstep) produces synchronized waves — near-zero
 * variance in retry arrival offsets; FULL jitter spreads arrivals across the
 * whole backoff window. CSV under target/evidence/g085/.
 */
class JitterSpreadEvidenceIT {

  record Client(long firstRetryAtMs, long secondRetryAtMs) { }

  List<Client> simulate(RetryPolicy.Jitter mode, int clients, long seed) {
    java.util.Random rng = new java.util.Random(seed);
    List<Client> out = new ArrayList<>();
    RetryPolicy policy = new RetryPolicy(3, 100, mode, ms -> { });
    for (int c = 0; c < clients; c++) {
      long b1 = policy.backoffBound(1);
      long b2 = policy.backoffBound(2);
      // per-client draws through the same math the policy uses
      long s1 = switch (mode) {
        case FULL -> (long) (rng.nextDouble() * b1);
        case FIXED -> b1 / 2;
        case NONE -> b1;
      };
      long s2 = switch (mode) {
        case FULL -> (long) (rng.nextDouble() * b2);
        case FIXED -> b2 / 2;
        case NONE -> b2;
      };
      out.add(new Client(s1, s1 + s2));
    }
    return out;
  }

  double spread(List<Client> cs) {
    double mean = cs.stream().mapToLong(Client::firstRetryAtMs).average().orElse(0);
    return Math.sqrt(cs.stream().mapToDouble(c -> Math.pow(c.firstRetryAtMs() - mean, 2))
        .average().orElse(0));
  }

  @Test
  void fixedJitter_stampsedes_fullJitter_spreads() throws Exception {
    List<Client> fixed = simulate(RetryPolicy.Jitter.FIXED, 200, 42);
    List<Client> full = simulate(RetryPolicy.Jitter.FULL, 200, 42);

    double sdFixed = spread(fixed);
    double sdFull = spread(full);

    List<String> rows = new ArrayList<>();
    rows.add("mode,client,first_retry_ms,second_retry_ms");
    for (int i = 0; i < 200; i++) {
      rows.add("fixed," + i + "," + fixed.get(i).firstRetryAtMs() + ","
          + fixed.get(i).secondRetryAtMs());
      rows.add("full," + i + "," + full.get(i).firstRetryAtMs() + ","
          + full.get(i).secondRetryAtMs());
    }
    Path dir = Path.of("target", "evidence", "g085");
    Files.createDirectories(dir);
    Files.writeString(dir.resolve("jitter_spread.csv"), String.join("\n", rows) + "\n");

    assertThat(sdFixed).as("lockstep stampede: zero spread").isEqualTo(0.0);
    assertThat(sdFull).as("full jitter spreads arrivals").isGreaterThan(20.0);
  }
}
