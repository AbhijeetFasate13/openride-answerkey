package com.openride.trip.fsm;

import static org.assertj.core.api.Assertions.assertThat;

import com.openride.common.AbstractIntegrationTest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
public class TripLifecycleIT extends AbstractIntegrationTest {

  @Autowired JdbcTemplate jdbc;
  @org.springframework.boot.test.web.server.LocalServerPort int port;

  private String base() {
    return "http://127.0.0.1:" + port;
  }

  private UUID rider() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO users (id, email, phone, name) VALUES (?, ?, ?, ?)",
        id, "fsm-" + id + "@t.openride", "+919" + Math.abs(id.hashCode()) % 1_000_000_000,
        "FSM Rider");
    return id;
  }

  private UUID driver() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO users (id, email, phone, name) VALUES (?, ?, ?, ?)",
        id, "drv-" + id + "@t.openride", "+918" + Math.abs(id.hashCode()) % 1_000_000_000,
        "FSM Driver");
    jdbc.update(
        "INSERT INTO drivers (id, license_number, status) VALUES (?, ?, 'AVAILABLE')",
        id, Long.toHexString(System.nanoTime()).toUpperCase());
    return id;
  }

  private UUID trip(String status) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO trips (id, rider_id, pickup_lat, pickup_lng, dropoff_lat, dropoff_lng, "
            + "vehicle_type, status) VALUES (?, ?, 12.97, 77.59, 12.98, 77.60, 'CAR', ?)",
        id, rider(), status);
    return id;
  }

  private ResponseEntity<String> post(UUID tripId, String action, String body, String key,
      String apiKey) {
    HttpHeaders h = new HttpHeaders();
    h.set("Content-Type", "application/json");
    h.set("Idempotency-Key", key);
    h.set("X-Api-Key", apiKey);
    return rest.exchange(base() + "/api/v1/trips/" + tripId + "/" + action, HttpMethod.POST,
        new HttpEntity<>(body, h), String.class);
  }

  private ResponseEntity<String> replayTwice(UUID tripId, String action, String body,
      String key) {
    ResponseEntity<String> r1 = post(tripId, action, body, key, "it-" + key);
    ResponseEntity<String> r2 = post(tripId, action, body, key, "it-" + key);
    assertThat(r2.getBody()).isEqualTo(r1.getBody());
    assertThat(r2.getStatusCode()).isEqualTo(r1.getStatusCode());
    return r1;
  }

  private int auditRows(UUID tripId) {
    Integer n = jdbc.queryForObject(
        "SELECT count(*) FROM trip_transitions WHERE trip_id = ?", Integer.class, tripId);
    return n == null ? 0 : n;
  }

  private String statusOf(UUID tripId) {
    return jdbc.queryForObject("SELECT status FROM trips WHERE id = ?", String.class, tripId);
  }

  @Test
  @Order(1)
  void happyWalkReplaysAreByteIdenticalWithSingleAuditRowPerAction() {
    ResponseEntity<String> r1 = post(trip("REQUESTED"), "assign",
        "{\"driver_id\":\"" + driver() + "\"}", "k1", "it-k1");
    assertThat(r1.getStatusCode()).isEqualTo(HttpStatus.CONFLICT)
        .as("REQUESTED -> DRIVER_ASSIGNED is not a legal edge");

    List<String> actions = List.of("arriving", "at-pickup", "start", "complete");

    UUID t2 = trip("MATCHING");
    String assignBody = "{\"driver_id\":\"" + driver() + "\"}";
    replayTwice(t2, "assign", assignBody, "w0");
    int expectedRows = 1;
    for (int i = 0; i < actions.size(); i++) {
      ResponseEntity<String> first = replayTwice(t2, actions.get(i), "", "w" + (i + 1));
      expectedRows++;
      assertThat(first.getStatusCode()).isEqualTo(HttpStatus.OK);
      assertThat(auditRows(t2)).isEqualTo(expectedRows);
    }
    assertThat(statusOf(t2)).isEqualTo("TRIP_COMPLETED");

    var log = jdbc.queryForList(
        "SELECT from_status, to_status FROM trip_transitions WHERE trip_id = ? ORDER BY id",
        t2);
    assertThat(log).hasSize(5);
  }

  @Test
  @Order(2)
  void illegalTransitionIs409ProblemNamingBothStates() {
    UUID t = trip("REQUESTED");
    ResponseEntity<String> r =
        post(t, "complete", "", "ill-1", "it-ill-1");
    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    assertThat(r.getHeaders().getContentType().toString()).contains("problem");
    assertThat(r.getBody()).contains("\"current_state\":\"REQUESTED\"");
    assertThat(r.getBody()).contains("\"requested_state\":\"TRIP_COMPLETED\"");
    assertThat(auditRows(t)).isZero();
    assertThat(statusOf(t)).isEqualTo("REQUESTED");
  }

  @Test
  @Order(3)
  void terminalStatesRejectEverythingIncludingLateRetries() {
    UUID t = trip("EXPIRED");
    String assignBody = "{\"driver_id\":\"" + driver() + "\"}";
    for (String action : List.of("assign", "arriving", "at-pickup", "start", "complete")) {
      String body = action.equals("assign") ? assignBody : "";
      ResponseEntity<String> r = post(t, action, body, "term-" + action, "it-term-" + action);
      assertThat(r.getStatusCode()).as("%s on EXPIRED", action).isEqualTo(HttpStatus.CONFLICT);
    }
    ResponseEntity<String> c = post(t, "cancel", "{\"by\":\"RIDER\"}", "term-cancel", "it-tc");
    assertThat(c.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
  }

  @Test
  @Order(4)
  void cancelActorVocabulary() {
    UUID tRider = trip("DRIVER_ASSIGNED");
    assertThat(post(tRider, "cancel", "{\"by\":\"RIDER\"}", "cv-r", "it-cv-r").getStatusCode())
        .isEqualTo(HttpStatus.OK);
    assertThat(statusOf(tRider)).isEqualTo("CANCELLED_RIDER");

    UUID tDriver = trip("DRIVER_ASSIGNED");
    assertThat(post(tDriver, "cancel", "{\"by\":\"DRIVER\"}", "cv-d", "it-cv-d").getStatusCode())
        .isEqualTo(HttpStatus.OK);
    assertThat(statusOf(tDriver)).isEqualTo("CANCELLED_DRIVER");

    UUID tSys = trip("REQUESTED");
    ResponseEntity<String> bad =
        post(tSys, "cancel", "{\"by\":\"SYSTEM\"}", "cv-s", "it-cv-s");
    assertThat(bad.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
  }

  @Test
  @Order(5)
  void sameKeyDifferentBodyIsRejected() {
    UUID t = trip("REQUESTED");
    post(t, "cancel", "{\"by\":\"RIDER\"}", "mm-1", "it-mm-1a");
    ResponseEntity<String> again =
        post(t, "cancel", "{\"by\":\"DRIVER\"}", "mm-1", "it-mm-1b");
    assertThat(again.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
  }

  @Test
  @Order(6)
  void cancelStormExactlyOneWinner() throws Exception {
    UUID t = trip("REQUESTED");
    int n = 50;
    ExecutorService pool = Executors.newFixedThreadPool(n);
    List<Future<ResponseEntity<String>>> futures = new ArrayList<>();
    java.util.concurrent.CountDownLatch startGate = new java.util.concurrent.CountDownLatch(1);
    for (int i = 0; i < n; i++) {
      final String key = "storm-" + t + "-" + i;
      final String apiKey = "storm-key-" + i;
      futures.add(pool.submit((Callable<ResponseEntity<String>>) () -> {
        startGate.await();
        return post(t, "cancel", "{\"by\":\"RIDER\"}", key, apiKey);
      }));
    }
    startGate.countDown();
    int ok = 0, conflict = 0, other = 0;
    for (Future<ResponseEntity<String>> f : futures) {
      HttpStatus s = (HttpStatus) f.get().getStatusCode();
      switch (s) {
        case OK -> ok++;
        case CONFLICT -> conflict++;
        default -> other++;
      }
    }
    pool.shutdown();
    assertThat(ok).isEqualTo(1);
    assertThat(conflict).isEqualTo(n - 1);
    assertThat(other).isZero();
    assertThat(statusOf(t)).isEqualTo("CANCELLED_RIDER");
    assertThat(auditRows(t)).isEqualTo(1);
  }

  @Test
  @Order(7)
  void concurrentSameKeyExecutesOnceAllResponsesIdentical() throws Exception {
    UUID t = trip("MATCHING");
    UUID d = driver();
    assertThat(post(t, "assign", "{\"driver_id\":\"" + d + "\"}", "dup-pre-a", "it-dup-p")
        .getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(post(t, "arriving", "", "dup-pre-b", "it-dup-p").getStatusCode())
        .isEqualTo(HttpStatus.OK);
    assertThat(post(t, "at-pickup", "", "dup-pre-c", "it-dup-p").getStatusCode())
        .isEqualTo(HttpStatus.OK);
    assertThat(post(t, "start", "", "dup-pre-d", "it-dup-p").getStatusCode())
        .isEqualTo(HttpStatus.OK);
    int n = 8;
    ExecutorService pool = Executors.newFixedThreadPool(n);
    java.util.concurrent.CountDownLatch gate = new java.util.concurrent.CountDownLatch(1);
    List<Future<ResponseEntity<String>>> futures = new ArrayList<>();
    for (int i = 0; i < n; i++) {
      futures.add(pool.submit((Callable<ResponseEntity<String>>) () -> {
        gate.await();
        return post(t, "complete", "", "dup-" + t, "it-dup");
      }));
    }
    gate.countDown();
    String body0 = futures.get(0).get().getBody();
    org.springframework.http.HttpStatusCode code0 = futures.get(0).get().getStatusCode();
    for (Future<ResponseEntity<String>> f : futures) {
      assertThat(f.get().getBody()).isEqualTo(body0);
      assertThat(f.get().getStatusCode()).isEqualTo(code0);
    }
    pool.shutdown();
    assertThat(code0).isEqualTo(HttpStatus.OK);
    assertThat(auditRows(t)).isEqualTo(5)
        .as("4 pre-walk transitions + exactly ONE complete execution");
    Integer effects = jdbc.queryForObject(
        "SELECT count(*) FROM intent_effects WHERE dedup_key = ?", Integer.class,
        "notify-completed-" + t);
    assertThat(effects).isEqualTo(1);
  }

  @Test
  @Order(8)
  void reconciliationQueryEveryStatusChangeHasAuditRow() {
    var fsmMismatches = jdbc.queryForList(
        "SELECT count(*) AS n FROM trips t "
            + "WHERE t.status IN ('DRIVER_ARRIVING','DRIVER_AT_PICKUP','TRIP_STARTED',"
            + "'TRIP_COMPLETED','CANCELLED_RIDER','CANCELLED_DRIVER') "
            + "AND NOT EXISTS (SELECT 1 FROM trip_transitions tr "
            + "WHERE tr.trip_id = t.id AND tr.to_status = t.status)");
    assertThat(((Number) fsmMismatches.get(0).get("n")).intValue()).isZero();
  }

  @Test
  @Order(9)
  void getExposesTransitionLog() {
    UUID t = trip("MATCHING");
    post(t, "assign", "{\"driver_id\":\"" + driver() + "\"}", "get-0", "it-get-0");
    ResponseEntity<String> g = rest.getForEntity(base() + "/api/v1/trips/" + t, String.class);
    assertThat(g.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(g.getBody()).contains("\"status\":\"DRIVER_ASSIGNED\"");
    assertThat(g.getBody()).contains("\"transition_log\":[");
    assertThat(g.getBody()).contains("\"from\":\"MATCHING\"");
    assertThat(g.getBody()).contains("\"to\":\"DRIVER_ASSIGNED\"");
  }

  @Test
  void missingIdempotencyKeyIs400() {
    UUID t = trip("REQUESTED");
    HttpHeaders h = new HttpHeaders();
    h.set("Content-Type", "application/json");
    ResponseEntity<String> r = rest.exchange(base() + "/api/v1/trips/" + t + "/complete",
        HttpMethod.POST, new HttpEntity<>("", h), String.class);
    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
  }
}
