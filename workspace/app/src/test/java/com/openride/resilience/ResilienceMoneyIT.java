package com.openride.resilience;

import static org.assertj.core.api.Assertions.assertThat;

import com.openride.payment.adapter.FlakyMockAdapter;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Guide 085 gates on the money path: retry≠duplicate-effect (M-* re-check),
 * non-retryable classification, breaker lifecycle with transition metrics,
 * deadline-propagation fail-fast. Knobs flipped at runtime via the internal
 * control plane (resilience.internal-enabled=true).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers(disabledWithoutDocker = true)
class ResilienceMoneyIT {

  @Container
  static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

  @DynamicPropertySource
  static void props(DynamicPropertyRegistry r) {
    r.add("spring.datasource.url", postgres::getJdbcUrl);
    r.add("spring.datasource.username", postgres::getUsername);
    r.add("spring.datasource.password", postgres::getPassword);
    r.add("psp.mock.profile", () -> "flaky");
    r.add("psp.mock.flaky.timeout-pct", () -> "0");
    r.add("psp.mock.flaky.duplicate-pct", () -> "0");
    r.add("psp.mock.flaky.unknown-state-pct", () -> "0");
    r.add("psp.mock.flaky.error5xx-pct", () -> "0");
    r.add("resilience.internal-enabled", () -> "true");
    r.add("resilience.breaker.min-calls", () -> "20");
    r.add("resilience.breaker.failure-ratio", () -> "0.5");
    r.add("resilience.breaker.open-ms", () -> "2000");
    r.add("resilience.retry.base-ms", () -> "20");
  }

  @Autowired TestRestTemplate rest;
  @Autowired JdbcTemplate jdbc;
  @org.springframework.beans.factory.annotation.Value("${local.server.port}") int port;

  /** Latency-evidence transport (see FAILURE_LOG F-085-05): JDK factory,
   *  no HttpURLConnection stall artifact. */
  private final org.springframework.web.client.RestTemplate fast =
      new org.springframework.web.client.RestTemplate(
          new org.springframework.http.client.JdkClientHttpRequestFactory());

  public ResilienceMoneyIT() {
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

  ResponseEntity<Map> post(String path, String key, HttpHeaders extra) {
    return rest.exchange(path, HttpMethod.POST,
        new HttpEntity<>(null, key(key)), Map.class);
  }

  @SuppressWarnings("unchecked")
  void knobs(double t, double d, double u, double e) {
    rest.postForEntity("/internal/resilience/psp-profile",
        Map.of("timeoutPct", t, "duplicatePct", d,
            "unknownStatePct", u, "error5xxPct", e), Map.class);
  }

  String breakerState() {
    ResponseEntity<Map> s = rest.getForEntity("/internal/resilience/state", Map.class);
    List<Map<String, Object>> bs = (List<Map<String, Object>>) s.getBody().get("breakers");
    return bs.stream().filter(b -> "psp".equals(b.get("dependency")))
        .findFirst().map(b -> (String) b.get("state")).orElse("NONE");
  }

  int attempts(UUID paymentId, String key) {
    Integer n = jdbc.queryForObject(
        "SELECT count(*) FROM payment_attempts WHERE payment_id = ? AND request_key = ?",
        Integer.class, paymentId, key);
    return n == null ? 0 : n;
  }

  @Test
  void m85a_wireTimeout_retriedInternally_exactlyOneEffect() {
    knobs(100, 0, 0, 0);                              // every fresh key times out
    try {
      UUID p = createPayment(50000);
      long t0 = System.currentTimeMillis();
      ResponseEntity<Map> auth =
          post("/api/v1/payments/" + p + "/authorize", "ra", null);
      long elapsed = System.currentTimeMillis() - t0;
      // In-process same-key retries replay PSP truth → success WITHOUT a
      // second HTTP call from us; effect lands exactly once.
      assertThat(auth.getStatusCode().value()).isEqualTo(200);
      assertThat(auth.getBody().get("status")).isEqualTo("AUTHORIZED");
      assertThat(elapsed).isLessThan(3000);            // bounded by budget+backoff

      ResponseEntity<Map> cap = post("/api/v1/payments/" + p + "/capture", "rc", null);
      assertThat(cap.getStatusCode().value()).isEqualTo(200);
      assertThat((List<String>) cap.getBody().get("ledger_txn_ids")).hasSize(1);

      Integer txns = jdbc.queryForObject(
          "SELECT count(*) FROM ledger_transactions WHERE reference LIKE 'pay_" + p + ":%'",
          Integer.class);
      assertThat(txns).isEqualTo(1);                  // M-2/M-3 hold under retries

      ResponseEntity<Map> verbatim =
          post("/api/v1/payments/" + p + "/capture", "rc", null);
      assertThat(verbatim.getBody()).isEqualTo(cap.getBody());
    } finally {
      knobs(0, 0, 0, 0);
    }
  }

  @Test
  void m85b_definitiveRejection_zeroRetries() {
    knobs(0, 0, 0, 100);                               // 5xx-style definitive refusal
    try {
      UUID p = createPayment(40000);
      ResponseEntity<Map> auth =
          post("/api/v1/payments/" + p + "/authorize", "nr", null);
      assertThat(auth.getStatusCode().value()).isEqualTo(502);
      assertThat(attempts(p, "nr")).isEqualTo(1);      // NOT retried — abuse guard
    } finally {
      knobs(0, 0, 0, 0);
    }
  }

  @Test
  void m85c_breakerLifecycle_open_failFast_probe_close() throws Exception {
    knobs(0, 0, 0, 100);                               // dependency fully down
    try {
      for (int i = 0; i < 20; i++) {
        UUID p = createPayment(10000);
        post("/api/v1/payments/" + p + "/authorize", "bl-" + i, null);
      }
      assertThat(breakerState()).isEqualTo("OPEN");

      UUID victim = createPayment(11000);
      long t0 = System.currentTimeMillis();
      ResponseEntity<Map> fastResp = fast.postForEntity(
          "http://localhost:" + port + "/api/v1/payments/" + victim + "/authorize",
          new HttpEntity<>(null, key("bl-fast")), Map.class);
      long ms = System.currentTimeMillis() - t0;
      // Fail FAST: milliseconds, not the 3s authorize budget. Server-side
      // segment timings (F-085-05): ≤3ms inside the app.
      assertThat(fastResp.getStatusCode().value()).isEqualTo(503);
      assertThat(ms).isLessThan(1000);
      assertThat(attempts(victim, "bl-fast")).isEqualTo(1);

      knobs(0, 0, 0, 0);                               // dependency recovers
      Thread.sleep(2200);                              // > open-ms ⇒ probe due
      UUID healed = createPayment(12000);
      ResponseEntity<Map> probe =
          post("/api/v1/payments/" + healed + "/authorize", "bl-probe", null);
      assertThat(probe.getStatusCode().value()).isEqualTo(200);
      assertThat(breakerState()).isEqualTo("CLOSED");  // probe success re-closes

      ResponseEntity<Map> normal =
          post("/api/v1/payments/" + healed + "/capture", "bl-cap", null);
      assertThat(normal.getBody().get("status")).isEqualTo("CAPTURED");
    } finally {
      knobs(0, 0, 0, 0);
    }
  }

  @Test
  void m85d_propagatedDeadline_capsRetryLoop_failsFast504() {
    knobs(100, 0, 0, 0);
    try {
      UUID p = createPayment(13000);
      HttpHeaders h = key("dl");
      h.set(Deadline.HEADER, String.valueOf(System.currentTimeMillis() + 30));
      long t0 = System.currentTimeMillis();
      ResponseEntity<Map> resp = rest.exchange(
          "/api/v1/payments/" + p + "/authorize", HttpMethod.POST,
          new HttpEntity<>(null, h), Map.class);
      long ms = System.currentTimeMillis() - t0;
      assertThat(resp.getStatusCode().value()).isEqualTo(504);
      assertThat(ms).isLessThan(1500);                 // budget respected end-to-end
      assertThat(attempts(p, "dl")).isEqualTo(1);      // no sleep past deadline
    } finally {
      knobs(0, 0, 0, 0);
    }
  }
}
