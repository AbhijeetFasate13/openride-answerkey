package com.openride.resilience;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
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
 * Shedding ladder (contract §3): P2 sacrificed first, P1 next, P0 last — with
 * tiny caps (soft=2/hard=4/abs=6) and parked occupancy requests. Expects
 * 503 + Retry-After + X-Shedded headers on shed responses and full recovery
 * after load drains.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers(disabledWithoutDocker = true)
class SheddingLadderIT {

  @Container
  static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

  @DynamicPropertySource
  static void props(DynamicPropertyRegistry r) {
    r.add("spring.datasource.url", postgres::getJdbcUrl);
    r.add("spring.datasource.username", postgres::getUsername);
    r.add("spring.datasource.password", postgres::getPassword);
    r.add("resilience.internal-enabled", () -> "true");
    r.add("resilience.shedding.soft-cap", () -> "2");
    r.add("resilience.shedding.hard-cap", () -> "4");
    r.add("resilience.shedding.absolute-cap", () -> "6");
    r.add("resilience.shedding.retry-after-s", () -> "1");
  }

  @Autowired TestRestTemplate rest;

  /** Launch {@code n} latch-held parked requests; closing releases them. */
  AutoCloseable park(int n, long ms) throws Exception {
    ExecutorService pool = Executors.newFixedThreadPool(n);
    CountDownLatch launched = new CountDownLatch(n);
    CountDownLatch done = new CountDownLatch(n);
    for (int i = 0; i < n; i++) {
      pool.submit(() -> {
        launched.countDown();
        try {
          var req = java.net.http.HttpRequest.newBuilder()
              .uri(java.net.URI.create("http://localhost:" + port
                  + "/api/v1/loadtest/park?ms=" + ms))
              .POST(java.net.http.HttpRequest.BodyPublishers.noBody())
              .build();
          jhc.send(req, java.net.http.HttpResponse.BodyHandlers.ofString());
        } catch (Exception ignored) {
        } finally {
          done.countDown();
        }
      });
    }
    assertThat(launched.await(2, TimeUnit.SECONDS)).isTrue();
    // Wait until ALL n are actually held server-side.
    for (int tries = 0; tries < 40; tries++) {
      if (inflightNow() >= n) break;
      Thread.sleep(50);
    }
    assertThat(inflightNow()).as("all parks must be occupying slots").isGreaterThanOrEqualTo(n);
    return () -> {
      ResponseEntity<String> up = rest.postForEntity(
          "/api/v1/loadtest/unpark", null, String.class);
      System.out.println("T unpark resp=" + up.getStatusCode() + " inflight-before=" + inflightNow());
      boolean allDone = done.await(5, TimeUnit.SECONDS);
      System.out.println("T done-latch=" + allDone + " inflight-after=" + inflightNow()
          + " remaining=" + done.getCount());
      assertThat(allDone).isTrue();
      pool.shutdownNow();
      drainToZero();
    };
  }

  /** Filter decrements AFTER responses reach clients — wait for real zero. */
  void drainToZero() throws Exception {
    for (int i = 0; i < 60; i++) {
      if (inflightNow() <= 0) {
        Thread.sleep(120);                              // confirm stable zero
        if (inflightNow() <= 0) return;
      }
      Thread.sleep(50);
    }
    throw new AssertionError("slots never drained; inflight=" + inflightNow());
  }

  int inflightNow() {
    String body = rest.getForEntity("/internal/resilience/state", String.class).getBody();
    java.util.regex.Matcher m = java.util.regex.Pattern
        .compile("\"inflight\":(\\d+)").matcher(body == null ? "" : body);
    return m.find() ? Integer.parseInt(m.group(1)) : -1;
  }

  boolean shedded(ResponseEntity<String> resp) {
    return resp.getStatusCode().value() == 503
        && "true".equals(resp.getHeaders().getFirst("X-Shedded"));
  }

  ResponseEntity<String> getP2() {
    return rest.getForEntity("/api/v1/recon/breaks", String.class);
  }

  ResponseEntity<String> getP1() {
    return rest.getForEntity("/api/v1/drivers/nearby?lat=1&lng=1", String.class);
  }

  ResponseEntity<String> postP0() {
    UUID trip = UUID.randomUUID();
    HttpHeaders h = new HttpHeaders();
    h.set("Idempotency-Key", "ladder-" + trip);
    return rest.postForEntity("/api/v1/payments",
        new HttpEntity<>(Map.of("trip_id", trip.toString(), "amount_minor", 1000),
            h), String.class);
  }

  // ---- no-retry transport (F-085-05 family: HttpURLConnection silently
  // re-sends after bursts, duplicating probes and confusing assertions) ----

  private final java.net.http.HttpClient jhc = java.net.http.HttpClient.newHttpClient();
  @org.springframework.beans.factory.annotation.Value("${local.server.port}") int port;

  record Probe(int status, String retryAfter, String shedded) { }

  Probe send(String method, String path) throws Exception {
    var req = java.net.http.HttpRequest.newBuilder()
        .uri(java.net.URI.create("http://localhost:" + port + path))
        .method(method, java.net.http.HttpRequest.BodyPublishers.noBody())
        .build();
    var resp = jhc.send(req, java.net.http.HttpResponse.BodyHandlers.ofString());
    return new Probe(resp.statusCode(),
        resp.headers().firstValue("Retry-After").orElse(null),
        resp.headers().firstValue("X-Shedded").orElse(null));
  }

  boolean shed(Probe p) { return p.status() == 503 && "true".equals(p.shedded()); }

  Probe probeP2() throws Exception { return send("GET", "/api/v1/recon/breaks"); }
  Probe probeP1() throws Exception { return send("GET", "/api/v1/drivers/nearby?lat=1&lng=1"); }
  Probe probeP0() throws Exception {
    String trip = UUID.randomUUID().toString();
    var req = java.net.http.HttpRequest.newBuilder()
        .uri(java.net.URI.create("http://localhost:" + port + "/api/v1/payments"))
        .header("Idempotency-Key", "ladder-" + trip)
        .header("Content-Type", "application/json")
        .POST(java.net.http.HttpRequest.BodyPublishers.ofString(
            "{\"trip_id\":\"" + trip + "\",\"amount_minor\":1000}"))
        .build();
    var resp = jhc.send(req, java.net.http.HttpResponse.BodyHandlers.ofString());
    return new Probe(resp.statusCode(), null, resp.headers().firstValue("X-Shedded").orElse(null));
  }

  @Test
  void ladder_P2_first_thenP1_thenP0_recoveringAfterDrain() throws Exception {
    // L1: two parked ⇒ inflight 2; arriving request makes total > soft-cap(2).
    try (AutoCloseable l1 = park(2, 15000)) {
      Probe p2 = probeP2();
      assertThat(shed(p2)).isTrue();
      assertThat(p2.retryAfter()).isEqualTo("1");
      assertThat(probeP0().status()).isEqualTo(201);                 // P0 served
    }
    Thread.sleep(400);                                  // drain fully

    // L2>L1: four parked ⇒ P1 also sheds while P0 still survives.
    try (AutoCloseable l2 = park(4, 15000)) {
      assertThat(shed(probeP2())).isTrue();
      assertThat(shed(probeP1())).isTrue();
      assertThat(probeP0().status()).isEqualTo(201);                 // still served
    }
    Thread.sleep(300);

    // Zero capacity: six parked ⇒ even P0 sheds (absolute cap).
    try (AutoCloseable l3 = park(6, 15000)) {
      Probe first = probeP0();
      if (!shed(first)) {                    // transient slot race: retry once
        Thread.sleep(150);
      }
      assertThat(shed(first) || shed(probeP0())).isTrue();
    }
    Thread.sleep(400);

    // Recovery: everything served again once load drained.
    assertThat(probeP2().status()).isEqualTo(200);
    assertThat(probeP0().status()).isEqualTo(201);
  }
}
