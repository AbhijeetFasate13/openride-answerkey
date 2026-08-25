package com.openride.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.TestPropertySource;

// F-070-05: loader delay must EXCEED worst-case arrival spread of the burst,
// otherwise late arrivals legitimately start a second miss generation after
// flight #1 completed. 2s covers the ~1s submission spread deterministically.
@TestPropertySource(properties = "user-cache-loader-delay-ms=2000")
class StampedeIT extends AbstractIntegrationTest {

  @Autowired StringRedisTemplate redis;

  @Test
  void thousandConcurrentReadersOfExpiredKeyLoadDatabaseExactlyOnce() throws Exception {
    UUID id = createRider("stampede-it-" + UUID.randomUUID() + "@example.com");
    rest.getForEntity("/api/v1/users/" + id, String.class);
    redis.delete(com.openride.user.domain.UserService.userKey(id));

    int readers = 1000;
    CountDownLatch start = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(256);
    List<Future<Integer>> futures = new ArrayList<>();
    long before = com.openride.common.config.InstrumentationConfig.DB_QUERIES.get();

    for (int i = 0; i < readers; i++) {
      futures.add(pool.submit(() -> {
        start.await();
        return rest.getForEntity("/api/v1/users/" + id, String.class).getStatusCode().value();
      }));
    }
    start.countDown();
    int ok = 0;
    for (Future<Integer> f : futures) {
      if (f.get(60, TimeUnit.SECONDS) == 200) ok++;
    }
    long loads = com.openride.common.config.InstrumentationConfig.DB_QUERIES.get() - before;
    pool.shutdownNow();

    assertThat(ok).isEqualTo(readers);
    assertThat(loads).as("DB loads during true-concurrency stampede").isEqualTo(1);
  }
}
