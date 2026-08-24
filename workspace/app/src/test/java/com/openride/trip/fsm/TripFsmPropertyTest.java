package com.openride.trip.fsm;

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

class TripFsmPropertyTest {

  static final PostgreSQLContainer<?> PG =
      new PostgreSQLContainer<>("postgres:16-alpine")
          .withCommand("postgres -c max_connections=200");

  static JdbcTemplate JDBC;
  static TransitService TRANSIT;
  static UUID RIDER;

  @BeforeAll
  static void boot() {
    PG.start();
    DataSource ds = new SimpleDriverDataSource(
        new Driver(),
        PG.getJdbcUrl().replace("localhost", "127.0.0.1"),
        PG.getUsername(), PG.getPassword());
    Flyway.configure().dataSource(ds).load().migrate();
    JDBC = new JdbcTemplate(ds);
    var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
    TRANSIT = new TransitService(JDBC, tx, 0,
        new IntentExecutor(JDBC, tx, 0, false,
            new org.springframework.beans.factory.ObjectProvider<
                com.openride.common.events.EventPublisher>() {
              @Override
              public com.openride.common.events.EventPublisher getIfAvailable() {
                return null; // no broker on this bare context
              }
            }));
    RIDER = UUID.randomUUID();
    JDBC.update(
        "INSERT INTO users (id, email, phone, name) VALUES (?, ?, ?, ?)",
        RIDER, "prop-rider@t.openride", "+919000000000", "Prop Rider");
  }

  @AfterAll
  static void stop() {
    PG.stop();
  }

  private static final int TRIPS = 3;
  private static final int SEQUENCES = 10_000;
  private static final long SEED = 20260823L;

  private final UUID[] ids = new UUID[TRIPS];
  private final TripStatus[] model = new TripStatus[TRIPS];

  @Test
  void tenThousandRandomSequencesOnlyLegalPathsPersisted() {
    Random rnd = new Random(SEED);
    TripStatus[] all = TripStatus.values();
    int appliedTotal = 0;
    for (int s = 0; s < SEQUENCES; s++) {
      freshTrips();
      int applied = 0;
      int len = 1 + rnd.nextInt(6);
      for (int step = 0; step < len; step++) {
        int tripIdx = rnd.nextInt(TRIPS);
        TripStatus target = all[rnd.nextInt(all.length)];
        TripStatus current = model[tripIdx];
        boolean legal = TripStatus.isLegal(current, target);
        if (legal) {
          assertThat(TRANSIT.transit(ids[tripIdx], target, "RIDER",
              "prop-" + tripIdx + "-" + target + "-" + System.nanoTime()))
              .isTrue();
          model[tripIdx] = target;
          applied++;
        } else {
          assertThatThrownBy(() -> TRANSIT.transit(ids[tripIdx], target, "RIDER",
              "prop-illegal-" + System.nanoTime()))
              .isInstanceOf(IllegalTransitionException.class);
        }
        assertThat(statusOf(tripIdx)).isEqualTo(model[tripIdx].name());
      }
      Integer auditRows = JDBC.queryForObject(
          "SELECT count(*) FROM trip_transitions WHERE trip_id IN (?, ?, ?)", Integer.class,
          ids[0], ids[1], ids[2]);
      assertThat(auditRows).isEqualTo(applied + TRIPS);
      appliedTotal += applied;
      cleanupTrips();
    }
    System.out.println("[property] sequences=" + SEQUENCES
        + " appliedTransitions=" + appliedTotal);
    assertThat(appliedTotal).isGreaterThan(SEQUENCES / 10)
        .as("generator must exercise plenty of legal transitions too");
  }

  private void freshTrips() {
    for (int i = 0; i < TRIPS; i++) {
      ids[i] = UUID.randomUUID();
      model[i] = TripStatus.MATCHING;
      JDBC.update(
          "INSERT INTO trips (id, rider_id, pickup_lat, pickup_lng, dropoff_lat, dropoff_lng, "
              + "vehicle_type, status) VALUES (?, ?, 12.9, 77.5, 12.9, 77.6, 'CAR', 'REQUESTED')",
          ids[i], RIDER);
      TRANSIT.transit(ids[i], TripStatus.MATCHING, "SYSTEM", "seed-" + ids[i]);
    }
  }

  private void cleanupTrips() {
    JDBC.update("DELETE FROM trip_transitions WHERE trip_id IN (?, ?, ?)",
        ids[0], ids[1], ids[2]);
    JDBC.update("DELETE FROM pending_intents WHERE trip_id IN (?, ?, ?)",
        ids[0], ids[1], ids[2]);
    JDBC.update("DELETE FROM trips WHERE id IN (?, ?, ?)", ids[0], ids[1], ids[2]);
  }

  private String statusOf(int i) {
    return JDBC.queryForObject("SELECT status FROM trips WHERE id = ?", String.class, ids[i]);
  }
}
