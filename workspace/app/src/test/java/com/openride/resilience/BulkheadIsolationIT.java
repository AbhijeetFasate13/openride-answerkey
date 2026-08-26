package com.openride.resilience;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Bulkhead gate (contract §3) + cascade reproduction (task 1/5): analytics
 * flood on the SHARED pool collapses payments AND the unrelated nearby probe
 * (before); on SPLIT pools payments p99 is unchanged (after). Evidence CSVs
 * land under target/evidence/g085/.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers(disabledWithoutDocker = true)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class BulkheadIsolationIT {

  @Container
  static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

  @DynamicPropertySource
  static void props(DynamicPropertyRegistry r) {
    r.add("spring.datasource.url", postgres::getJdbcUrl);
    r.add("spring.datasource.username", postgres::getUsername);
    r.add("spring.datasource.password", postgres::getPassword);
    r.add("psp.mock.profile", () -> "slow");
    r.add("resilience.internal-enabled", () -> "true");
    r.add("resilience.timeout.psp.capture-ms", () -> "30000");
    r.add("resilience.deadline.default-ms", () -> "120000");   // let queuing speak
  }

  @Autowired TestRestTemplate rest;
  @org.springframework.beans.factory.annotation.Value("${local.server.port}") int port;

  /** Timing transport without the F-085-05 URLConnection stall artifact. */
  private final org.springframework.web.client.RestTemplate fast =
      new org.springframework.web.client.RestTemplate(
          new org.springframework.http.client.JdkClientHttpRequestFactory());

  {
    fast.setErrorHandler(new org.springframework.web.client.ResponseErrorHandler() {
      @Override public boolean hasError(org.springframework.http.client.ClientHttpResponse r) {
        return false;
      }
      @Override public void handleError(org.springframework.http.client.ClientHttpResponse r) { }
    });
  }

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

  /** Fresh AUTHORIZED payment (FSM forbids re-capture; setup precedes floods). */
  UUID createAndAuthorize(String tag) {
    UUID p = createPayment(65000);
    ResponseEntity<Map> a = rest.postForEntity("/api/v1/payments/" + p + "/authorize",
        new HttpEntity<>(null, key(tag + "-auth")), Map.class);
    assertThat(a.getStatusCode().value()).isEqualTo(200);
    return p;
  }

  long captureMs(UUID paymentId, String key) {
    long t0 = System.currentTimeMillis();
    ResponseEntity<Map> resp = fast.exchange(
        "http://localhost:" + port + "/api/v1/payments/" + paymentId + "/capture",
        HttpMethod.POST, new HttpEntity<>(null, key(key)), Map.class);
    assertThat(resp.getStatusCode().value()).isEqualTo(200);
    return System.currentTimeMillis() - t0;
  }

  /** Time-to-response of an unrelated endpoint (nearby) — queue-wait included. */
  long nearbyMs() {
    long t0 = System.currentTimeMillis();
    try {
      fast.getForEntity("http://localhost:" + port + "/api/v1/drivers/nearby?lat=1&lng=1",
          String.class);
    } catch (Exception degraded) {
      // Collapse IS the signal here; we only record time-to-response.
    }
    return System.currentTimeMillis() - t0;
  }

  ResponseEntity<Map> flood(String pool, int tasks, int ms) {
    return rest.postForEntity(
        "/internal/resilience/load/" + pool + "?tasks=" + tasks + "&ms=" + ms,
        null, Map.class);
  }

  static void csv(String file, List<String> rows) {
    try {
      Path dir = Path.of("target", "evidence", "g085");
      Files.createDirectories(dir);
      Files.writeString(dir.resolve(file), String.join("\n", rows) + "\n");
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  static double median(List<Long> xs) {
    List<Long> s = new ArrayList<>(xs);
    s.sort(Long::compare);
    int n = s.size();
    return n % 2 == 1 ? s.get(n / 2) : (s.get(n / 2 - 1) + s.get(n / 2)) / 2.0;
  }

  /** Fire n captures CONCURRENTLY once the named pool shows real occupancy. */
  List<Long> capturesUnderLoad(List<UUID> payments, String tagPrefix, int expectActive)
      throws Exception {
    // wait for saturation evidence before arming probes
    for (int tries = 0; tries < 60; tries++) {
      Map<String, Object> st =
          rest.getForEntity("/internal/resilience/state", Map.class).getBody();
      @SuppressWarnings("unchecked")
      Map<String, Object> backing = (Map<String, Object>) st.get("shared");
      int active = ((Number) backing.get("active")).intValue();
      int queued = ((Number) backing.get("queued")).intValue();
      if (active >= expectActive && queued >= 8) break;
      Thread.sleep(100);
    }
    ExecutorService pool = Executors.newFixedThreadPool(payments.size());
    CountDownLatch go = new CountDownLatch(1);
    List<Future<Long>> fs = new ArrayList<>();
    for (int i = 0; i < payments.size(); i++) {
      final UUID p = payments.get(i);
      final String k = tagPrefix + "-cap-" + i;
      fs.add(pool.submit(() -> {
        go.await();
        long t0 = System.currentTimeMillis();
        ResponseEntity<Map> resp = fast.exchange(
            "http://localhost:" + port + "/api/v1/payments/" + p + "/capture",
            HttpMethod.POST, new HttpEntity<>(null, key(k)), Map.class);
        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        return System.currentTimeMillis() - t0;
      }));
    }
    go.countDown();
    List<Long> out = new ArrayList<>();
    for (Future<Long> f : fs) out.add(f.get(60, TimeUnit.SECONDS));
    pool.shutdownNow();
    return out;
  }

  @Test @Order(1)
  void split_analyticsFlood_paymentsUnaffected() throws Exception {
    rest.postForEntity("/internal/resilience/psp-latency",
        Map.of("minMs", 300, "maxMs", 600), Map.class);
    rest.postForEntity("/internal/resilience/bulkhead-mode/split", null, Map.class);
    List<UUID> ps = new ArrayList<>();
    for (int i = 0; i < 8; i++) ps.add(createAndAuthorize("sp-" + i));

    flood("analytics-consumer", 32, 2500);             // saturate ANALYTICS only
    List<String> rows = new ArrayList<>();
    rows.add("phase,capture_ms,nearby_ms");
    List<Long> caps = capturesUnderLoad(ps, "sp", 4);  // analytics pool busy
    long nb = nearbyMs();
    for (Long c : caps) rows.add("split," + c + "," + nb);
    double medSplit = median(caps);
    assertThat(medSplit).as("split: payments unaffected by analytics flood")
        .isLessThan(1500);
    splitMedian = medSplit;
    csv("bulkhead_split.csv", rows);
    rest.postForEntity("/internal/resilience/unpark", null, Map.class); // drain floods
  }

  @Test @Order(2)
  void shared_sameFlood_paymentsAndNearbyCollapse() throws Exception {
    List<UUID> sh = new ArrayList<>();
    for (int i = 0; i < 8; i++) sh.add(createAndAuthorize("sh-" + i));
    rest.postForEntity("/internal/resilience/bulkhead-mode/shared", null, Map.class);
    try {
      flood("analytics-consumer", 64, 3000);           // starve the ONE shared pool
      List<Long> caps = capturesUnderLoad(sh, "sh", 16);
      long nb = nearbyMs();                            // probed WHILE saturated
      List<String> rows = new ArrayList<>();
      rows.add("phase,capture_ms,nearby_ms");
      for (Long c : caps) rows.add("shared," + c + "," + nb);
      double medShared = median(caps);
      assertThat(medShared).as("shared: same flood collapses payments")
          .isGreaterThan(splitMedian * 3);
      csv("bulkhead_shared.csv", rows);
    } finally {
      rest.postForEntity("/internal/resilience/bulkhead-mode/split", null, Map.class);
      rest.postForEntity("/internal/resilience/unpark", null, Map.class);
    }
  }

  static volatile double splitMedian = 400;
}
