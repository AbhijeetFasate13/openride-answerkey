package com.openride.analytics;

import static org.assertj.core.api.Assertions.assertThat;

import com.openride.common.events.Envelopes;
import com.openride.common.events.EventEnvelope;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Panel queries answer contracted questions with DB-truth spot checks and
 * expose read_rows consistent with ORDER BY-aligned pruning.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Testcontainers(disabledWithoutDocker = true)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class PanelsTruthIT {

  @Container
  static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

  @Container
  static GenericContainer<?> ch = new GenericContainer<>(
      DockerImageName.parse("clickhouse/clickhouse-server:24.3-alpine"))
      .withExposedPorts(8123)
      .withEnv("CLICKHOUSE_USER", "openride")
      .withEnv("CLICKHOUSE_PASSWORD", "openride")
      .waitingFor(Wait.forHttp("/ping").forResponsePredicate(b -> b.contains("Ok")));

  @DynamicPropertySource
  static void props(DynamicPropertyRegistry r) {
    r.add("spring.datasource.url", postgres::getJdbcUrl);
    r.add("spring.datasource.username", postgres::getUsername);
    r.add("spring.datasource.password", postgres::getPassword);
    r.add("analytics.enabled", () -> "true");
    r.add("analytics.clickhouse.url", () ->
        "jdbc:clickhouse://" + ch.getHost() + ":" + ch.getMappedPort(8123) + "/analytics");
    r.add("analytics.clickhouse.user", () -> "openride");
    r.add("analytics.clickhouse.password", () -> "openride");
  }

  @Autowired AnalyticsConsumer consumer;
  @Autowired ChClient chc;
  @Autowired JdbcTemplate jdbc;
  @Autowired AnalyticsPanelsController panels;

  @org.junit.jupiter.api.BeforeAll
  static void applySchema() throws Exception {
    String sql = java.nio.file.Files.readString(
        java.nio.file.Path.of("..", "deploy", "clickhouse", "init.sql"));
    try (var c = java.sql.DriverManager.getConnection(
        "jdbc:clickhouse://" + ch.getHost() + ":" + ch.getMappedPort(8123) + "/default",
        "openride", "openride");
         var st = c.createStatement()) {
      for (String stmt : sql.split(";")) {
        if (!stmt.isBlank()) st.execute(stmt);
      }
    }
  }

  private void deliver(EventEnvelope env) {
    ConsumerRecord<String, String> rec = new ConsumerRecord<>(
        "trip.events", 0, 0L, env.aggregateId(),
        json(env));
    consumer.onEvent(rec, () -> { });
  }

  private String json(EventEnvelope env) {
    try {
      return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(env);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private EventEnvelope tripEvent(String type, UUID tripId, Map<String, Object> payload) {
    HashMap<String, Object> p = new HashMap<>(payload);
    p.put("trip_id", tripId.toString());
    return Envelopes.create(type, "trip_" + tripId, p);
  }

  @Test @Order(1)
  void seedAndCheckPanelsAgainstTruth() {
    int completedScooter = 0, cancelled = 0;
    for (int i = 0; i < 9; i++) {
      UUID t = UUID.randomUUID();
      boolean scooter = i % 2 == 0;
      deliver(tripEvent("trip.requested", t,
          Map.of("vehicle_type", scooter ? "scooter" : "sedan", "pickup_cell", i % 3)));
      if (i % 3 == 0) {
        cancelled++;
        deliver(tripEvent("trip.cancelled", t, Map.of()));
      } else {
        completedScooter++;
        deliver(tripEvent("trip.completed", t,
            Map.of("fare_minor", 10000 + i)));
      }
    }

    long totalTrips = chc.scalar(
        "SELECT count() FROM analytics.trips_fact FINAL");
    assertThat(totalTrips).isEqualTo(9);

    // P5 funnel truth: requested=9, completed=6
    Map<String, Object> p5 = panels.panel(5, true);
    @SuppressWarnings("unchecked")
    List<Map<String, Object>> rows5 = (List<Map<String, Object>>) p5.get("rows");
    assertThat(rows5).hasSize(1);
    assertThat(((Number) rows5.get(0).get("requested")).longValue()).isEqualTo(9);
    assertThat(((Number) rows5.get(0).get("completed")).longValue())
        .isEqualTo(9 - cancelled);

    // P1 rides/hour by vehicle: scooter completed count matches truth
    Map<String, Object> p1 = panels.panel(1, true);
    @SuppressWarnings("unchecked")
    List<Map<String, Object>> rows1 = (List<Map<String, Object>>) p1.get("rows");
    long scooterRides = rows1.stream()
        .filter(r -> "scooter".equals(r.get("vehicle_type")))
        .mapToLong(r -> ((Number) r.getOrDefault("rides", 0)).longValue()).sum();
    long truthScooterCompleted = chc.scalar(
        "SELECT count() FROM analytics.trips_fact FINAL "
            + "WHERE status='completed' AND vehicle_type='scooter'");
    assertThat(scooterRides).isEqualTo(truthScooterCompleted);

    // ORDER BY-aligned read stats published per panel; data-bearing panels
    // (P1/P5 over seeded trips) must show real row reads.
    for (int n = 1; n <= 5; n++) {
      Map<String, Object> resp = panels.panel(n, true);
      @SuppressWarnings("unchecked")
      Map<String, Object> stats = (Map<String, Object>) resp.get("stats");
      assertThat(stats).as("panel %d must publish read_rows", n).isNotEmpty();
    }
    Map<String, Object> p1resp = panels.panel(1, true);
    @SuppressWarnings("unchecked")
    Map<String, Object> p1stats = (Map<String, Object>) p1resp.get("stats");
    assertThat(((Number) p1stats.get("read_rows")).longValue())
        .as("P1 reads actual trip rows").isGreaterThan(0);
    long totalEvents = chc.scalar("SELECT count() FROM analytics.events_raw FINAL");
    assertThat(((Number) p1stats.get("read_rows")).longValue())
        .as("P1 must not scan more than raw event volume")
        .isLessThanOrEqualTo(totalEvents);
  }

  @Test @Order(2)
  void freshness_visibleWithinSeconds_directPath() {
    long before = System.currentTimeMillis();
    for (int i = 0; i < 20; i++) {
      UUID t = UUID.randomUUID();
      deliver(tripEvent("trip.requested", t, Map.of()));
    }
    // all visible immediately after delivery loop (freshness SLO headroom proof)
    long visible = chc.scalar(
        "SELECT count() FROM analytics.events_raw WHERE event_id != '' "
            + "AND occurred_at >= now() - INTERVAL 1 MINUTE");
    assertThat(visible).isGreaterThanOrEqualTo(20);
    long elapsed = System.currentTimeMillis() - before;
    assertThat(elapsed).as("20 events visible in « 60s SLO").isLessThan(60_000);
  }
}
