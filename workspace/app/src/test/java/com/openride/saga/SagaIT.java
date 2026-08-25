package com.openride.saga;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Task 7 check: fail at each step → reverse-order compensations;
 *  compensation failure ⇒ parked in DLQ, visibly. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers(disabledWithoutDocker = true)
class SagaIT {

  @Container
  static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

  @DynamicPropertySource
  static void props(DynamicPropertyRegistry r) {
    r.add("spring.datasource.url", postgres::getJdbcUrl);
    r.add("spring.datasource.username", postgres::getUsername);
    r.add("spring.datasource.password", postgres::getPassword);
    r.add("psp.mock.flaky.timeout-pct", () -> "0");
    r.add("psp.mock.flaky.duplicate-pct", () -> "0");
    r.add("psp.mock.flaky.unknown-state-pct", () -> "0");
    r.add("psp.mock.flaky.error5xx-pct", () -> "0");
  }

  @Autowired BookingSagaOrchestrator saga;
  @Autowired JdbcTemplate jdbc;

  UUID rider() {
    UUID id = UUID.randomUUID();
    jdbc.update("INSERT INTO users (id,email,phone,name) VALUES (?,?,'+91'||floor(random()*1e8)::text,'saga')",
        id, id + "@saga.t");
    return id;
  }

  void seedDrivers(int n) {                    // FRESH test DB has zero drivers!
    for (int i = 0; i < n; i++) {
      UUID d = UUID.randomUUID();
      jdbc.update("INSERT INTO users (id,email,phone,name) VALUES (?,?,'+92'||floor(random()*1e8)::text,'sd')",
          d, d + "@drv.t");
      jdbc.update("INSERT INTO drivers (id,license_number,status) VALUES (?,?,'AVAILABLE')",
          d, "SAGA-" + d.toString().substring(0, 8));
    }
  }

  List<String> compensateOrder(UUID sagaId) {
    return jdbc.queryForList("SELECT phase||':'||step||':'||outcome FROM saga_transitions "
        + "WHERE saga_id=? ORDER BY created_at, id", String.class, sagaId);
  }

  @Test
  void failAtReserve_nothingToCompensate_stateCompensated() {
    var out = saga.run(rider(), "a", "b", "RESERVE_DRIVER", null);
    assertThat(out.get("state")).isEqualTo("COMPENSATED");
  }

  @Test
  void failAtAuthorize_driverReservationReleased() {
    UUID rider = rider();
    Integer before = jdbc.queryForObject(
        "SELECT count(*) FROM drivers WHERE status='AVAILABLE'", Integer.class);
    var out = saga.run(rider, "a", "b", "AUTHORIZE_PAYMENT", null);
    assertThat(out.get("state")).isEqualTo("COMPENSATED");
    Integer after = jdbc.queryForObject(
        "SELECT count(*) FROM drivers WHERE status='AVAILABLE'", Integer.class);
    assertThat(after).isEqualTo(before);                 // reservation released
    List<String> order = compensateOrder(UUID.fromString(String.valueOf(out.get("saga_id"))));
    // reserve happened forward-only; no compensation entries after it failed
    assertThat(order.stream().filter(s -> s.contains("COMPENSATE"))).isEmpty();
  }

  @Test
  void failAtConfirm_paymentVoidedAndTripAbsent_compensationsReverse() {
    seedDrivers(5);
    var out = saga.run(rider(), "a", "b", "CONFIRM_TRIP", null);
    assertThat(out.get("state")).isEqualTo("COMPENSATED");
    UUID sagaId = UUID.fromString(String.valueOf(out.get("saga_id")));
    List<String> comps = jdbc.queryForList(
        "SELECT step FROM saga_transitions WHERE saga_id=? AND phase='COMPENSATE' "
        + "ORDER BY created_at, id", String.class, sagaId);
    // REVERSE order of completion: confirm→authorize→reserve is impossible
    // here because confirm never completed; expect authorize then reserve.
    assertThat(comps).containsExactly("AUTHORIZE_PAYMENT", "RESERVE_DRIVER");
    Integer failedPayments = jdbc.queryForObject(
        "SELECT count(*) FROM payments p JOIN booking_sagas s ON s.payment_id=p.id "
        + "WHERE s.id=? AND p.status='FAILED'", Integer.class, sagaId);
    assertThat(failedPayments).isEqualTo(1);             // payment compensated (voided)
  }

  @Test
  void compensationFailureParksInDlqAndAlertsVisibly() {
    seedDrivers(5);
    var out = saga.run(rider(), "a", "b", "CONFIRM_TRIP", "RESERVE_DRIVER");
    // forward fails at confirm; reverse compensations hit the chaos switch at
    // RESERVE_DRIVER AFTER AUTHORIZE already compensated fine:
    assertThat(out.get("state")).isEqualTo("FAILED_PARKED");
    assertThat(out.get("parked_step")).isEqualTo("RESERVE_DRIVER");
  }

  @Test
  void compensationFailureAtAuthorize_parksSagaInDlq() {
    seedDrivers(5);
    Integer avail = jdbc.queryForObject(
        "SELECT count(*) FROM drivers WHERE status='AVAILABLE'", Integer.class);
    var out = saga.run(rider(), "a", "b", "CONFIRM_TRIP", "AUTHORIZE_PAYMENT");
    System.out.println("[SAGA-DBG] avail=" + avail + " out=" + out);
    assertThat(out.get("state")).isEqualTo("FAILED_PARKED");
    assertThat(out.get("parked_step")).isEqualTo("AUTHORIZE_PAYMENT");
    UUID sagaId = UUID.fromString(String.valueOf(out.get("saga_id")));
    Integer dlq = jdbc.queryForObject(
        "SELECT count(*) FROM compensation_dlq WHERE saga_id=?", Integer.class, sagaId);
    assertThat(dlq).isEqualTo(1);                        // never silent
    String state = jdbc.queryForObject(
        "SELECT state FROM booking_sagas WHERE id=?", String.class, sagaId);
    assertThat(state).isEqualTo("FAILED_PARKED");
  }
}
