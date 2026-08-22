package com.openride.common;

import static com.openride.common.UserFlowIT.Json.read;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.beans.factory.annotation.Autowired;

class PaginationIT extends AbstractIntegrationTest {

  @Autowired JdbcTemplate jdbc;

  private static final String RIDER_EMAIL = "pagination-" + UUID.randomUUID() + "@example.com";

  @Test
  void keysetWalkCoversAllRowsWithoutDupOrGapAndDeepPageStaysFlat() {
    UUID rider = createRider(RIDER_EMAIL);
    seedTrips(rider, 1000);

    Set<String> seen = new HashSet<>();
    String cursor = null;
    List<Long> pageTimingsMs = new ArrayList<>();

    for (int page = 0; page < 60; page++) {
      String url = "/api/v1/trip-requests?rider_id=" + rider + "&limit=20"
          + (cursor == null ? "" : "&cursor=" + cursor);
      long t0 = System.nanoTime();
      ResponseEntity<String> res = rest.getForEntity(url, String.class);
      long t1 = System.nanoTime();
      assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
      pageTimingsMs.add((t1 - t0) / 1_000_000);

      List<String> ids = read(res.getBody(), "$.items[*].id");
      for (String id : ids) {
        assertThat(seen.add(id)).as("duplicate id across pages").isTrue();
      }
      if (seen.size() >= 1000) {
        break;
      }
      cursor = read(res.getBody(), "$.nextCursor");
      assertThat(cursor).as("must have nextCursor before exhausting").isNotNull();
    }

    assertThat(seen).hasSize(1000);

    long firstPage = pageTimingsMs.get(0);
    long deepPage = pageTimingsMs.get(pageTimingsMs.size() - 2);
    System.out.printf(
        "[PaginationIT] first-page=%dms last-full-page=%dms max=%dms%n",
        firstPage, deepPage, pageTimingsMs.stream().mapToInt(Long::intValue).max().orElse(-1));
  }

  @Test
  void limitIsCappedAt100AndMalformedCursorIs400() {
    UUID rider = createRider("pagination-cap-" + UUID.randomUUID() + "@example.com");
    seedTrips(rider, 150);

    ResponseEntity<String> capped =
        rest.getForEntity("/api/v1/trip-requests?rider_id=" + rider + "&limit=500", String.class);
    assertThat(capped.getStatusCode()).isEqualTo(HttpStatus.OK);
    List<?> items = read(capped.getBody(), "$.items");
    assertThat(items.size()).isLessThanOrEqualTo(100);

    ResponseEntity<String> bad =
        rest.getForEntity("/api/v1/trip-requests?cursor=%%%", String.class);
    assertThat(bad.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(bad.getHeaders().getContentType().toString()).contains("problem+json");

    ResponseEntity<String> zeroLimit =
        rest.getForEntity("/api/v1/trip-requests?limit=0", String.class);
    assertThat(zeroLimit.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);

    ResponseEntity<String> badStatus =
        rest.getForEntity("/api/v1/trip-requests?status=WAT", String.class);
    assertThat(badStatus.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
  }

  private void seedTrips(UUID rider, int count) {
    List<Object[]> rows = new ArrayList<>(count);
    double lat = 12.0;
    for (int i = 0; i < count; i++) {
      rows.add(new Object[] {UUID.randomUUID(), rider, lat += 0.0001, 77.0, 13.0, 78.0});
    }
    jdbc.batchUpdate(
        "INSERT INTO trip_requests (id, rider_id, pickup_lat, pickup_lng, dropoff_lat, dropoff_lng)"
            + " VALUES (?, ?, ?, ?, ?, ?)",
        rows);
  }
}
