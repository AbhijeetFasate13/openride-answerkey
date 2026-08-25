package com.openride.payment;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
 * M-2 + M-3 gates. Flaky profile at timeout-pct=100: every FRESH key times
 * out (PSP truth: charge happened), every same-key retry replays SUCCESS.
 * Convergence to exactly-once is the whole point.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers(disabledWithoutDocker = true)
class PaymentMoneyIT {

  @Container
  static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

  @DynamicPropertySource
  static void props(DynamicPropertyRegistry r) {
    r.add("spring.datasource.url", postgres::getJdbcUrl);
    r.add("spring.datasource.username", postgres::getUsername);
    r.add("spring.datasource.password", postgres::getPassword);
    r.add("psp.mock.flaky.timeout-pct", () -> "100");
    r.add("psp.mock.flaky.duplicate-pct", () -> "0");
    r.add("psp.mock.flaky.unknown-state-pct", () -> "0");
    r.add("psp.mock.flaky.error5xx-pct", () -> "0");
    r.add("webhook.retry.delays-ms", () -> "0,50,100,200,400,800,1600");
  }

  @Autowired TestRestTemplate rest;
  @Autowired JdbcTemplate jdbc;

  HttpHeaders key(String k) {
    HttpHeaders h = new HttpHeaders();
    h.set("Idempotency-Key", k);
    return h;
  }

  UUID createPayment(long amount) {
    UUID trip = UUID.randomUUID();
    Map<String, Object> body = Map.of("trip_id", trip.toString(), "amount_minor", amount);
    ResponseEntity<Map> resp = rest.postForEntity("/api/v1/payments",
        new HttpEntity<>(body, key("mk-" + trip)), Map.class);
    assertThat(resp.getStatusCode().value()).isEqualTo(201);
    return UUID.fromString((String) resp.getBody().get("payment_id"));
  }

  ResponseEntity<Map> post(String path, String key) {
    return rest.exchange(path, HttpMethod.POST,
        new HttpEntity<>(new HttpHeaders(), key(key)), Map.class);
  }

  @Test
  void m3_timeoutThenSameKeyRetry_convergesWithVerbatimResult() {
    UUID p = createPayment(50000);
    post("/api/v1/payments/" + p + "/authorize", "a1");            // times out
    ResponseEntity<Map> again = post("/api/v1/payments/" + p + "/authorize", "a1");
    assertThat(again.getBody().get("status")).isEqualTo("AUTHORIZED");

    post("/api/v1/payments/" + p + "/capture", "c1");              // times out
    ResponseEntity<Map> cap = post("/api/v1/payments/" + p + "/capture", "c1");
    assertThat(cap.getBody().get("status")).isEqualTo("CAPTURED");
    List<String> txnIds = (List<String>) cap.getBody().get("ledger_txn_ids");
    assertThat(txnIds).hasSize(1);

    ResponseEntity<Map> replay = post("/api/v1/payments/" + p + "/capture", "c1");
    assertThat(replay.getBody()).isEqualTo(cap.getBody());          // verbatim

    Integer txns = jdbc.queryForObject(
        "SELECT count(*) FROM ledger_transactions WHERE reference LIKE 'pay_" + p + ":%'",
        Integer.class);
    assertThat(txns).isEqualTo(1);                                  // single effect

    Map<String, Object> view =
        rest.getForEntity("/api/v1/payments/" + p, Map.class).getBody();
    assertThat(view.get("status")).isEqualTo("CAPTURED");
    assertThat((List<?>) view.get("attempts")).size().isGreaterThanOrEqualTo(3);
  }

  @Test
  void m2_concurrentDuplicateCaptures_exactlyOneEffect() throws Exception {
    UUID p = createPayment(75000);
    post("/api/v1/payments/" + p + "/authorize", "auth");           // times out
    post("/api/v1/payments/" + p + "/authorize", "auth");           // converges
    post("/api/v1/payments/" + p + "/capture", "m2");               // times out, seeds truth

    ExecutorService pool = Executors.newFixedThreadPool(20);
    CountDownLatch start = new CountDownLatch(1);
    List<Future<ResponseEntity<Map>>> futures = new java.util.ArrayList<>();
    for (int i = 0; i < 100; i++) {
      futures.add(pool.submit(() -> {
        start.await();
        return post("/api/v1/payments/" + p + "/capture", "m2");
      }));
    }
    start.countDown();
    int successes = 0;
    for (Future<ResponseEntity<Map>> f : futures) {
      ResponseEntity<Map> r = f.get();
      if (r.getBody() != null && "CAPTURED".equals(r.getBody().get("status"))) successes++;
    }
    pool.shutdown();

    Integer captureTxns = jdbc.queryForObject(
        "SELECT count(*) FROM ledger_transactions WHERE reference LIKE 'pay_"
            + p + ":capture%'", Integer.class);
    Integer debitRows = jdbc.queryForObject(
        "SELECT count(*) FROM ledger_entries e JOIN ledger_transactions t ON t.id=e.txn_id "
        + "WHERE t.reference LIKE 'pay_" + p + ":capture%' AND e.direction='D' "
        + "AND e.amount_minor=75000", Integer.class);
    String status = jdbc.queryForObject(
        "SELECT status FROM payments WHERE id=?", String.class, p);

    assertThat(captureTxns).isEqualTo(1);                           // ONE ledger txn
    assertThat(debitRows).isEqualTo(1);                             // ONE charge effect
    assertThat(status).isEqualTo("CAPTURED");
    assertThat(successes).isEqualTo(100);                           // all hear success
  }

  @Test
  void refundFlow_proportionalSplitAndTerminalRefunded() {
    UUID p = createPayment(20000);
    post("/api/v1/payments/" + p + "/authorize", "ar");             // timeout
    post("/api/v1/payments/" + p + "/authorize", "ar");             // converge
    post("/api/v1/payments/" + p + "/capture", "cp");               // timeout
    post("/api/v1/payments/" + p + "/capture", "cp");               // converge → CAPTURED

    ResponseEntity<Map> rf = rest.exchange("/api/v1/payments/" + p + "/refund",
        HttpMethod.POST,
        new HttpEntity<>(Map.of("amount_minor", 20000), key("r1")), Map.class);
    if (rf.getStatusCode().value() == 504) {                        // first attempt times out
      rf = rest.exchange("/api/v1/payments/" + p + "/refund", HttpMethod.POST,
          new HttpEntity<>(Map.of("amount_minor", 20000), key("r1")), Map.class);
    }
    assertThat(rf.getStatusCode().value()).isEqualTo(202);
    assertThat(rf.getBody().get("status")).isEqualTo("REFUND_PENDING"); // contract verbatim

    Long revenueDr = jdbc.queryForObject(
        "SELECT COALESCE(SUM(amount_minor),0) FROM ledger_entries e "
        + "JOIN ledger_transactions t ON t.id=e.txn_id JOIN ledger_accounts a ON a.id=e.account_id "
        + "WHERE t.reference LIKE 'pay_" + p + ":refund%' AND a.name='platform_revenue' "
        + "AND e.direction='D'", Long.class);
    assertThat(revenueDr).isEqualTo(3000);                          // proportional split
    String st = jdbc.queryForObject(
        "SELECT status FROM payments WHERE id=?", String.class, p);
    assertThat(st).isEqualTo("REFUNDED");                           // A-803 terminal advance
  }
}
