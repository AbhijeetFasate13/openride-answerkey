package com.openride.common;

import static com.openride.common.UserFlowIT.Json.read;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class CacheAsideIT extends AbstractIntegrationTest {

  @Autowired StringRedisTemplate redis;

  @Autowired com.openride.common.config.InstrumentationConfig marker; // context presence

  private long queries() {
    return com.openride.common.config.InstrumentationConfig.DB_QUERIES.get();
  }

  @Test
  void secondReadWithinTtlPerformsZeroAdditionalDbQueries() {
    UUID id = createRider("cache-user-" + UUID.randomUUID() + "@example.com");

    long before = queries();
    ResponseEntity<String> first = rest.getForEntity("/api/v1/users/" + id, String.class);
    long afterFirst = queries();
    assertThat(first.getStatusCode()).isEqualTo(HttpStatus.OK);

    for (int i = 0; i < 5; i++) {
      ResponseEntity<String> cached = rest.getForEntity("/api/v1/users/" + id, String.class);
      assertThat(cached.getBody()).isEqualTo(first.getBody());
    }
    long afterCached = queries();

    assertThat(afterFirst - before).isGreaterThanOrEqualTo(1);
    assertThat(afterCached).isEqualTo(afterFirst);
  }

  @Test
  void negativeDriverCacheLoadsDatabaseExactlyOnce() {
    UUID ghost = UUID.randomUUID();
    long before = queries();
    for (int i = 0; i < 100; i++) {
      ResponseEntity<String> res = rest.getForEntity("/api/v1/drivers/" + ghost, String.class);
      assertThat(res.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }
    long delta = queries() - before;
    assertThat(delta).as("100 bogus lookups must load DB exactly once").isEqualTo(1);
  }
}
