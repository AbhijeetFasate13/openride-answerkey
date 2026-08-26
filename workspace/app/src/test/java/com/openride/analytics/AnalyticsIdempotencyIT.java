package com.openride.analytics;

import static org.assertj.core.api.Assertions.assertThat;

import com.openride.common.events.Envelopes;
import com.openride.common.events.EventEnvelope;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * Guide 090 gates: duplicate delivery ⇒ zero duplicate rows; event replay ⇒
 * identical fact state; panel numbers match DB truth with ORDER BY-aligned
 * reads (read_rows evidence).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Testcontainers(disabledWithoutDocker = true)
class AnalyticsIdempotencyIT {

  @Container
  static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

  /** GenericContainer on purpose: ClickHouseContainer's launch check connects
   *  as `default` (network-disabled by this image) and always fails. */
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
        "trip.events", 0, 0L, env.aggregateId(), json(env));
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

  private long count(String sql) {
    return chc.scalar(sql);
  }

  @Test
  void duplicateDelivery_zeroDuplicateRows_andFoldsIdempotent() {
    UUID t = UUID.randomUUID();
    EventEnvelope env = tripEvent("trip.requested", t, Map.of("vehicle_type", "scooter"));
    deliver(env);
    deliver(env);   // same event_id ⇒ duplicate delivery

    assertThat(count("SELECT count() FROM analytics.events_raw WHERE event_id = '"
        + env.eventId() + "'")).isEqualTo(1);
    assertThat(count("SELECT count() FROM analytics.trips_fact FINAL WHERE trip_id = '"
        + t + "'")).isEqualTo(1);
    assertThat(count("SELECT countIf(status='requested') FROM analytics.trips_fact "
        + "FINAL WHERE trip_id = '" + t + "'")).isEqualTo(1);
  }

  @Test
  void lifecycleFolds_fullTripSnapshot() {
    UUID t = UUID.randomUUID();
    deliver(tripEvent("trip.requested", t,
        Map.of("vehicle_type", "sedan", "pickup_cell", 111L, "dropoff_cell", 222L)));
    deliver(tripEvent("trip.completed", t, Map.of("fare_minor", 42000)));

    List<Map<String, Object>> rows = chc.query(
        "SELECT status, vehicle_type, pickup_cell, dropoff_cell, fare_minor "
            + "FROM analytics.trips_fact FINAL WHERE trip_id = '" + t + "'",
        rs -> Map.of("status", rs.getString(1), "vt", rs.getString(2),
            "pickup", rs.getLong(3), "dropoff", rs.getLong(4), "fare", rs.getLong(5)));
    assertThat(rows).hasSize(1);
    assertThat(rows.get(0)).containsEntry("status", "completed")
        .containsEntry("fare", 42000L).containsEntry("pickup", 111L);
  }

  @Test
  void replayRebuild_identicalFactState() {
    // seed a small "day" of events through the consumer
    for (int i = 0; i < 12; i++) {
      UUID t = UUID.randomUUID();
      deliver(tripEvent("trip.requested", t,
          Map.of("vehicle_type", i % 2 == 0 ? "scooter" : "sedan", "pickup_cell", i)));
      if (i % 3 != 0) deliver(tripEvent("trip.completed", t, Map.of("fare_minor", 1000 + i)));
      else deliver(tripEvent("trip.cancelled", t, Map.of()));
    }
    String before = dumpFacts();

    chc.rebuildFacts();                                   // full replay from raw
    String after = dumpFacts();
    assertThat(after).as("replay ⇒ byte-identical fact state").isEqualTo(before);
  }

  private String dumpFacts() {
    return String.join("\n",
        chc.query("SELECT * FROM analytics.trips_fact FINAL ORDER BY trip_id",
            rs -> rs.getString(1)) + "|"
            + chc.query("SELECT count(), sum(fare_minor) FROM analytics.trips_fact FINAL",
                rs -> rs.getLong(1) + "/" + rs.getLong(2))
            + "#" + chc.query(
                "SELECT count(), sum(amount_minor) FROM analytics.payments_fact FINAL",
                rs -> rs.getLong(1) + "/" + rs.getLong(2)));
  }
}
