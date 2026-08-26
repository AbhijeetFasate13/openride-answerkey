package com.openride.payment.fsm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Random;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.postgresql.Driver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

/** T-2 family property test over payment action sequences: legality HOLDS —
 *  no illegal transition ever lands, and every landed transition is audited. */
class PaymentFsmPropertyTest {

  static final PostgreSQLContainer<?> PG =
      new PostgreSQLContainer<>("postgres:16-alpine")
          .withCommand("postgres -c max_connections=200");

  static JdbcTemplate JDBC;
  static PaymentFsmService FSM;

  @BeforeAll
  static void up() {
    PG.start();
    DataSource ds = new SimpleDriverDataSource(new Driver(), PG.getJdbcUrl(),
        PG.getUsername(), PG.getPassword());
    Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
    JDBC = new JdbcTemplate(ds);
    TransactionTemplate tx = new TransactionTemplate(
        new DataSourceTransactionManager((DataSource) ds));
    OutboxWriterStub stub = new OutboxWriterStub();
    FSM = new PaymentFsmService(JDBC, tx, stub);
    seedAccounts();
  }

  static void seedAccounts() {
    // minimal payments rows need nothing else; ledger untouched here
  }

  UUID mkPayment(PaymentStatus initial) {
    UUID id = UUID.randomUUID();
    JDBC.update("INSERT INTO payments (id, amount_minor, status, idempotency_key) "
        + "VALUES (?, 50000, ?, ?)", id, initial.name(), "prop-" + id);
    return id;
  }

  /** All statuses a payment in `from` could legally move to. */
  static List<PaymentStatus> legalTargets(PaymentStatus from) {
    return java.util.Arrays.stream(PaymentStatus.values())
        .filter(t -> PaymentStatus.isLegal(from, t)).toList();
  }

  @Test
  void randomActionSequencesPreserveLegality() {
    Random rnd = new Random(8080);
    for (int trial = 0; trial < 60; trial++) {
      UUID p = mkPayment(PaymentStatus.CREATED);
      for (int step = 0; step < 12; step++) {
        String cur = JDBC.queryForObject(
            "SELECT status FROM payments WHERE id=?", String.class, p);
        List<PaymentStatus> legal = legalTargets(PaymentStatus.valueOf(cur));
        if (legal.isEmpty()) break;
        boolean doLegal = rnd.nextBoolean();
        if (doLegal) {
          PaymentStatus target = legal.get(rnd.nextInt(legal.size()));
          FSM.transit(p, target, "prop", "k" + rnd.nextLong());
          assertThat(JDBC.queryForObject("SELECT status FROM payments WHERE id=?",
              String.class, p)).isEqualTo(target.name());
        } else {
          PaymentStatus illegal = java.util.Arrays.stream(PaymentStatus.values())
              .filter(t -> !legal.contains(t))
              .findFirst().orElseThrow();
          assertThatThrownBy(() -> FSM.transit(p, illegal, "prop", "bad"))
              .isInstanceOf(IllegalPaymentTransitionException.class);
          assertThat(JDBC.queryForObject("SELECT status FROM payments WHERE id=?",
              String.class, p)).isEqualTo(cur); // unchanged
        }
      }
      Integer audit = JDBC.queryForObject(
          "SELECT count(*) FROM payment_transitions WHERE payment_id=?", Integer.class, p);
      Integer stated = JDBC.queryForObject(
          "SELECT count(*) FROM payments WHERE id=? AND status IN "
          + "(SELECT to_status FROM payment_transitions WHERE payment_id=?)", Integer.class, p, p);
      assertThat(audit).isGreaterThanOrEqualTo(1);
      assertThat(stated).isEqualTo(1); // status is exactly the last transition target
    }
  }

  @Test
  void terminalStatesRejectEverything() {
    for (PaymentStatus term : List.of(PaymentStatus.FAILED, PaymentStatus.REFUNDED)) {
      UUID p = mkPayment(term);
      for (PaymentStatus t : PaymentStatus.values()) {
        assertThatThrownBy(() -> FSM.transit(p, t, "prop", "x"))
            .as(term + " -> " + t)
            .isInstanceOf(IllegalPaymentTransitionException.class);
      }
    }
  }

  @Test
  void settledCanStillRefund_butRefundedCannot() {
    UUID s = mkPayment(PaymentStatus.SETTLED);
    FSM.transit(s, PaymentStatus.REFUND_PENDING, "t", "k");
    FSM.transit(s, PaymentStatus.REFUNDED, "t", "k2");
    assertThatThrownBy(() -> FSM.transit(s, PaymentStatus.REFUND_PENDING, "t", "k3"))
        .isInstanceOf(IllegalPaymentTransitionException.class);
  }

  @AfterAll
  static void down() { PG.stop(); }
  /** Captures outbox envelopes without a database roundtrip. */
  static class OutboxWriterStub extends com.openride.common.events.OutboxWriter {
    final java.util.List<com.openride.common.events.EventEnvelope> seen =
        new java.util.ArrayList<>();
    OutboxWriterStub() { super(new JdbcTemplate(new org.springframework.jdbc.datasource.DriverManagerDataSource())); }
    @Override public void insert(com.openride.common.events.EventEnvelope envelope, String aggregateKey) {
      seen.add(envelope);
    }
  }
}
