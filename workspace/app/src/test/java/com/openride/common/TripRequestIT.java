package com.openride.common;

import static com.openride.common.UserFlowIT.Json.read;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class TripRequestIT extends AbstractIntegrationTest {

  private String createTrip(UUID riderId, double lat) {
    String body =
        "{\"riderId\":\"" + riderId
            + "\",\"pickup\":{\"lat\":" + lat + ",\"lng\":77.59},"
            + "\"dropoff\":{\"lat\":12.40,\"lng\":77.10}}";
    ResponseEntity<String> res =
        rest.postForEntity("/api/v1/trip-requests", jsonEntity(body), String.class);
    return res.getStatusCode().value() + "|" + res.getHeaders().getLocation();
  }

  @Test
  void createGetCancelAndValidationContract() {
    UUID rider = createRider("trip-flow-" + UUID.randomUUID() + "@example.com");

    ResponseEntity<String> created =
        rest.postForEntity(
            "/api/v1/trip-requests",
            jsonEntity(
                "{\"riderId\":\"" + rider
                    + "\",\"pickup\":{\"lat\":12.97,\"lng\":77.59},\"dropoff\":{\"lat\":12.40,\"lng\":77.10}}"),
            String.class);
    assertThat(created.getStatusCode().value()).isEqualTo(HttpStatus.CREATED.value());
    String createdStatus = read(created.getBody(), "$.status");
    assertThat(createdStatus).isEqualTo("REQUESTED");
    UUID tripId = UUID.fromString(read(created.getBody(), "$.id"));

    ResponseEntity<String> got = rest.getForEntity("/api/v1/trip-requests/" + tripId, String.class);
    assertThat(got.getStatusCode().value()).isEqualTo(HttpStatus.OK.value());

    assertThat(
            rest.getForEntity("/api/v1/trip-requests/" + UUID.randomUUID(), String.class)
                .getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);

    ResponseEntity<String> badLat =
        rest.postForEntity(
            "/api/v1/trip-requests",
            jsonEntity(
                "{\"riderId\":\"" + rider
                    + "\",\"pickup\":{\"lat\":999,\"lng\":77.59},\"dropoff\":{\"lat\":12.4,\"lng\":77.1}}"),
            String.class);
    assertThat(badLat.getStatusCode().value()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.value());

    ResponseEntity<String> unknownRider =
        rest.postForEntity(
            "/api/v1/trip-requests",
            jsonEntity(
                "{\"riderId\":\"" + UUID.randomUUID()
                    + "\",\"pickup\":{\"lat\":12.9,\"lng\":77.5},\"dropoff\":{\"lat\":12.4,\"lng\":77.1}}"),
            String.class);
    assertThat(unknownRider.getStatusCode().value()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.value());

    HttpEntity<Void> patch = new HttpEntity<>(null);
    ResponseEntity<String> cancel =
        rest.exchange("/api/v1/trip-requests/" + tripId + "/cancel", org.springframework.http.HttpMethod.PATCH,
            patch, String.class);
    assertThat(cancel.getStatusCode().value()).isEqualTo(HttpStatus.OK.value());
    String cancelledStatus = read(cancel.getBody(), "$.status");
    assertThat(cancelledStatus).isEqualTo("CANCELLED");

    ResponseEntity<String> second =
        rest.exchange("/api/v1/trip-requests/" + tripId + "/cancel", org.springframework.http.HttpMethod.PATCH,
            patch, String.class);
    assertThat(second.getStatusCode().value()).isEqualTo(HttpStatus.CONFLICT.value());
  }

  @Test
  void twentyConcurrentDoubleCancelsProduceExactlyOneWinnerEach() throws Exception {
    UUID rider = createRider("concurrent-cancel-" + UUID.randomUUID() + "@example.com");
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      for (int round = 0; round < 20; round++) {
        ResponseEntity<String> created =
            rest.postForEntity(
                "/api/v1/trip-requests",
                jsonEntity(
                    "{\"riderId\":\"" + rider
                        + "\",\"pickup\":{\"lat\":12.97,\"lng\":77.59},\"dropoff\":{\"lat\":12.4,\"lng\":77.1}}"),
                String.class);
        UUID tripId = UUID.fromString(read(created.getBody(), "$.id"));

        CountDownLatch latch = new CountDownLatch(1);
        List<Future<Integer>> results = new ArrayList<>();
        for (int t = 0; t < 2; t++) {
          results.add(
              pool.submit(
                  () -> {
                    latch.await();
                    return rest
                        .exchange(
                            "/api/v1/trip-requests/" + tripId + "/cancel",
                            org.springframework.http.HttpMethod.PATCH,
                            new HttpEntity<>(null),
                            String.class)
                        .getStatusCode()
                        .value();
                  }));
        }
        latch.countDown();
        int winners = 0;
        for (Future<Integer> f : results) {
          if (f.get(10, TimeUnit.SECONDS) == 200) {
            winners++;
          }
        }
        assertThat(winners).as("round " + round).isEqualTo(1);
      }
    } finally {
      pool.shutdownNow();
    }
  }
}
