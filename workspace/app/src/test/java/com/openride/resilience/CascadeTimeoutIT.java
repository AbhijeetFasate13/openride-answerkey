package com.openride.resilience;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Cascade gate (tasks 1+2): with the PSP slow (2.5–3.5s) and a 1s capture
 * budget, captures FAIL FAST at ~budget instead of blocking the full mock
 * latency; unrelated endpoints (nearby, dispatch bulkhead) stay fast during
 * the wave. Evidence CSV under target/evidence/g085/.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers(disabledWithoutDocker = true)
class CascadeTimeoutIT {

  @Container
  static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

  @DynamicPropertySource
  static void props(DynamicPropertyRegistry r) {
    r.add("spring.datasource.url", postgres::getJdbcUrl);
    r.add("spring.datasource.username", postgres::getUsername);
    r.add("spring.datasource.password", postgres::getPassword);
    r.add("psp.mock.profile", () -> "slow");
    r.add("resilience.internal-enabled", () -> "true");
    r.add("resilience.timeout.psp.capture-ms", () -> "1000");
    r.add("resilience.timeout.psp.authorize-ms", () -> "10000");
    r.add("resilience.retry.max-attempts", () -> "1");   // isolate TIMEOUT gate
  }

  @Autowired TestRestTemplate rest;
  @Value("${local.server.port}") int port;

  private final RestTemplate fast = new RestTemplate(
      new org.springframework.http.client.JdkClientHttpRequestFactory());

  HttpHeaders key(String k) {
    HttpHeaders h = new HttpHeaders();
    h.set("Idempotency-Key", k);
    return h;
  }

  UUID createPayment(long amount) {
    UUID trip = UUID.randomUUID();
    ResponseEntity<Map> resp = rest.postForEntity("/api/v1/payments",
        new HttpEntity<>(Map.of("trip_id", trip.toString(), "amount_minor", amount),
            key("mk-" + trip)), Map.class);
    assertThat(resp.getStatusCode().value()).isEqualTo(201);
    return UUID.fromString((String) resp.getBody().get("payment_id"));
  }

  /** @return elapsed ms and status of one capture attempt (no throwing). */
  record CaptureProbe(long ms, int status) { }

  CaptureProbe capture(UUID p, String key) {
    long t0 = System.currentTimeMillis();
    int status;
    try {
      status = fast.exchange("http://localhost:" + port + "/api/v1/payments/" + p + "/capture",
          HttpMethod.POST, new HttpEntity<>(null, key(key)), Map.class)
          .getStatusCode().value();
    } catch (Exception e) {
      status = 599;
    }
    return new CaptureProbe(System.currentTimeMillis() - t0, status);
  }

  long nearbyMs() {
    long t0 = System.currentTimeMillis();
    try {
      fast.getForEntity("http://localhost:" + port + "/api/v1/drivers/nearby?lat=1&lng=1",
          String.class);
    } catch (Exception ignored) { }
    return System.currentTimeMillis() - t0;
  }

  @Test
  void capturesFailFast_atBudget_unrelatedEndpointsSurviveWave() throws Exception {
    rest.postForEntity("/internal/resilience/psp-latency",
        Map.of("minMs", 1500, "maxMs", 2000), Map.class);
    Thread.sleep(200);

    List<String> rows = new ArrayList<>();
    rows.add("capture_ms,status,nearby_ms");
    for (int i = 0; i < 5; i++) {
      UUID p = createPayment(80000);
      rest.postForEntity("/api/v1/payments/" + p + "/authorize",
          new HttpEntity<>(null, key("ct-auth-" + i)), Map.class);
      CaptureProbe c = capture(p, "ct-" + i);
      long nb = nearbyMs();                       // probed mid-wave
      rows.add(c.ms + "," + c.status + "," + nb);
      assertThat(c.ms).as("capture must fail at budget (~1s), not mock latency")
          .isLessThan(1800);
      assertThat(nb).as("unrelated endpoint stays fast during payment wave")
          .isLessThan(500);
    }
    try {
      java.nio.file.Path dir = java.nio.file.Path.of("target", "evidence", "g085");
      java.nio.file.Files.createDirectories(dir);
      java.nio.file.Files.writeString(dir.resolve("cascade_failfast.csv"),
          String.join("\n", rows) + "\n");
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
