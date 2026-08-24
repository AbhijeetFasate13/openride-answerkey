package com.openride.trip.fsm;

import static org.assertj.core.api.Assertions.assertThat;

import com.openride.common.events.KafkaIntegrationTest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Guide 060 task 3 check: completing a trip through the FSM leaves the
 * contracted events on trip.events with key = trip id, in transition order.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
public class TripEventsE2EIT extends KafkaIntegrationTest {

  @Autowired JdbcTemplate jdbc;
  @org.springframework.boot.test.web.server.LocalServerPort int port;

  private String base() {
    return "http://127.0.0.1:" + port; // F-050-02
  }

  @Test
  @org.junit.jupiter.api.Order(1)
  void fsmWalkPublishesContractedEventsInOrder() throws Exception {
    UUID rider = UUID.randomUUID();
    jdbc.update("INSERT INTO users (id, email, phone, name) VALUES (?, ?, ?, ?)",
        rider, "e2e-" + rider + "@t.openride", "+919" + Math.abs(rider.hashCode()),
        "E2E Rider");
    UUID driver = UUID.randomUUID();
    jdbc.update("INSERT INTO users (id, email, phone, name) VALUES (?, ?, ?, ?)",
        driver, "e2edrv-" + driver + "@t.openride", "+918" + Math.abs(driver.hashCode()),
        "E2E Driver");
    jdbc.update("INSERT INTO drivers (id, license_number, status) VALUES (?, ?, 'AVAILABLE')",
        driver, Long.toHexString(System.nanoTime()).toUpperCase());
    UUID trip = UUID.randomUUID();
    jdbc.update("INSERT INTO trips (id, rider_id, pickup_lat, pickup_lng, dropoff_lat, "
        + "dropoff_lng, vehicle_type, status) VALUES (?, ?, 12.9, 77.6, 13.0, 77.7, 'SEDAN', "
        + "'MATCHING')", trip, rider);

    ResponseEntity<String> assigned =
        post("/api/v1/trips/" + trip + "/assign", "{\"driver_id\":\"" + driver + "\"}");
    assertThat(assigned.getStatusCode())
        .as("assign body: %s", assigned.getBody()).isEqualTo(HttpStatus.OK);
    ResponseEntity<String> arriving =
        post("/api/v1/trips/" + trip + "/arriving", "{}");
    assertThat(arriving.getStatusCode())
        .as("arriving body: %s", arriving.getBody()).isEqualTo(HttpStatus.OK);
    ResponseEntity<String> atPickup =
        post("/api/v1/trips/" + trip + "/at-pickup", "{}");
    assertThat(atPickup.getStatusCode())
        .as("at-pickup body: %s", atPickup.getBody()).isEqualTo(HttpStatus.OK);
    ResponseEntity<String> started =
        post("/api/v1/trips/" + trip + "/start", "{}");
    assertThat(started.getStatusCode())
        .as("start body: %s", started.getBody()).isEqualTo(HttpStatus.OK);
    ResponseEntity<String> done = post("/api/v1/trips/" + trip + "/complete", "{}");
    assertThat(done.getStatusCode())
        .as("complete body: %s", done.getBody()).isEqualTo(HttpStatus.OK);

    List<String> types = new ArrayList<>();
    AtomicBoolean finished = new AtomicBoolean(false);
    try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(Map.of(
        "bootstrap.servers", bootstrap(),
        "group.id", "e2e-probe-" + UUID.randomUUID(),
        "key.deserializer", org.apache.kafka.common.serialization.StringDeserializer.class
            .getName(),
        "value.deserializer", org.apache.kafka.common.serialization.StringDeserializer.class
            .getName(),
        "auto.offset.reset", "earliest",
        "enable.auto.commit", true))) {
      consumer.subscribe(List.of("trip.events"));
      var deadline = System.currentTimeMillis() + 45_000;
      while (!finished.get() && System.currentTimeMillis() < deadline) {
        for (ConsumerRecord<String, String> r : consumer.poll(Duration.ofMillis(500))) {
          if (r.key() != null && r.key().equals("trip_" + trip)) {
            var node = new com.fasterxml.jackson.databind.ObjectMapper().readTree(r.value());
            String type = node.get("event_type").asText();
            if (!types.contains(type)) {
              types.add(type);
            }
            if (type.equals("trip.completed")) {
              finished.set(true);
            }
          }
        }
      }
    }

    assertThat(types).containsExactly("trip.driver_assigned", "trip.started",
        "trip.completed");
  }

  private String bootstrap() {
    return KAFKA.getBootstrapServers().replace("PLAINTEXT://", "")
        .replaceFirst("localhost", "127.0.0.1");
  }

  private ResponseEntity<String> post(String path, String body) {
    HttpHeaders headers = new HttpHeaders();
    headers.set("Content-Type", "application/json");
    headers.set("Idempotency-Key", "e2e-" + path + "-" + UUID.randomUUID());
    return rest.exchange(base() + path, org.springframework.http.HttpMethod.POST,
        new HttpEntity<>(body, headers), String.class);
  }
}
