package com.openride.realtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.openride.common.AbstractIntegrationTest;

import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * Guide 030 task 5 checks: nearby serves available drivers from hot state,
 * excludes stale (TTL-expired) and OFFLINE ones; last_seen_ms_ago computed.
 */
class NearbyReadIT extends AbstractIntegrationTest {

  @LocalServerPort int port;
  @Autowired StringRedisTemplate redis;

  private record TestDriver(UUID id, String plate) {}

  @Test
  void nearbyReturnsAvailableFreshDriversOnly() throws Exception {
    TestDriver online = newDriver("near-online");
    TestDriver offline = newDriver("near-offline");

    flip(online.id(), "ONLINE");
    sendLocation(online.id(), 12.97160, 77.59460);
    flip(offline.id(), "ONLINE");
    sendLocation(offline.id(), 12.97170, 77.59470);
    flip(offline.id(), "OFFLINE"); // same area, but flipped off

    waitForPos(online.id());
    List<String> ids = nearbyIds(12.9716, 77.5946, 2000, 50);
    assertThat(ids).contains(online.id().toString());
    assertThat(ids).doesNotContain(offline.id().toString());

    // last_seen_ms_ago is computed and small for a fresh driver
    String body = nearbyBody(12.9716, 77.5946, 2000, 50);
    long seenMsAgo = ((Number) ((List<?>) JsonPath.read(body,
        "$[?(@.driver_id == '" + online.id() + "')].last_seen_ms_ago")).get(0)).longValue();
    org.assertj.core.api.Assertions.assertThat(seenMsAgo).isBetween(0L, 90_000L);

    // stale exclusion: expire the pos hash (the TTL mechanism) → geo ghost ignored
    redis.expire("pos:" + online.id(), java.time.Duration.ofMillis(100));
    Thread.sleep(250);
    assertThat(nearbyIds(12.9716, 77.5946, 2000, 50))
        .doesNotContain(online.id().toString());
  }

  @Test
  void nearbyRadiusContractIsEnforced() {
    ResponseEntity<String> tooBig =
        rest.getForEntity("/api/v1/drivers/nearby?lat=12.97&lng=77.59&radius_m=99999", String.class);
    assertThat(tooBig.getStatusCode()).isEqualTo(HttpStatus.OK); // clamped, not rejected

    ResponseEntity<String> missing =
        rest.getForEntity("/api/v1/drivers/nearby", String.class);
    assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
  }

  // ---- helpers ----

  private void flip(UUID driverId, String status) throws Exception {
    WebSocket ws = open(driverId);
    ws.sendText("{\"d\":\"" + driverId + "\",\"status\":\"" + status + "\",\"ts\":"
        + System.currentTimeMillis() + "}", true);
    String expected = status.equals("ONLINE") ? "AVAILABLE" : "OFFLINE";
    Awaitility.await().atMost(5, TimeUnit.SECONDS)
        .until(() -> expected.equals(statusInDb(driverId)));
    ws.abort();
  }

  private void sendLocation(UUID driverId, double lat, double lng) throws Exception {
    WebSocket ws = open(driverId);
    ws.sendText("{\"d\":\"" + driverId + "\",\"lat\":" + lat + ",\"lng\":" + lng
        + ",\"ts\":" + System.currentTimeMillis() + "}", true);
    ws.abort();
  }

  private WebSocket open(UUID driverId) throws Exception {
    return HttpClient.newHttpClient()
        .newWebSocketBuilder()
        .header("X-Driver-Id", driverId.toString())
        .buildAsync(URI.create("ws://localhost:" + port + "/ws/v1/driver/location"),
            new WebSocket.Listener() { })
        .get(10, TimeUnit.SECONDS);
  }

  private void waitForPos(UUID driverId) {
    Awaitility.await().atMost(5, TimeUnit.SECONDS).until(() ->
        Boolean.TRUE.equals(redis.hasKey("pos:" + driverId)));
  }

  private List<String> nearbyIds(double lat, double lng, int radiusM, int limit) {
    ResponseEntity<String> res = rest.getForEntity(
        "/api/v1/drivers/nearby?lat=" + lat + "&lng=" + lng
            + "&radius_m=" + radiusM + "&limit=" + limit, String.class);
    assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
    List<String> ids = new ArrayList<>();
    var list = (List<?>) JsonPath.read(res.getBody(), "$[*].driver_id");
    for (Object o : list) ids.add(o.toString());
    return ids;
  }

  private String nearbyBody(double lat, double lng, int radiusM, int limit) {
    ResponseEntity<String> res = rest.getForEntity(
        "/api/v1/drivers/nearby?lat=" + lat + "&lng=" + lng
            + "&radius_m=" + radiusM + "&limit=" + limit, String.class);
    return res.getBody();
  }

  private String statusInDb(UUID id) {
    return jdbc.queryForObject("SELECT status FROM drivers WHERE id = ?", String.class, id);
  }

  @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;

  private TestDriver newDriver(String tag) {
    String suffix = UUID.randomUUID().toString().substring(0, 8);
    String phone = "+919" + String.format("%09d",
        Math.abs(suffix.hashCode()) % 1_000_000_000);
    var res = rest.postForEntity("/api/v1/drivers", jsonEntity(
        "{\"email\":\"" + tag + "-" + suffix + "@test.io\",\"phone\":\"" + phone
            + "\",\"name\":\"D " + suffix + "\",\"licenseNumber\":\"LIC-" + suffix + "\"}"),
        Void.class);
    assertThat(res.getStatusCode().value()).isEqualTo(201);
    UUID id = UUID.fromString(res.getHeaders().getLocation().getPath().substring(
        "/api/v1/drivers/".length()));
    String plate = "KA" + Math.abs(suffix.hashCode()) % 10000 + "IT";
    var v = rest.postForEntity("/api/v1/drivers/" + id + "/vehicles",
        jsonEntity("{\"make\":\"Honda\",\"model\":\"Activa\",\"plate\":\"" + plate
            + "\",\"type\":\"BIKE\"}"), String.class);
    assertThat(v.getStatusCode().value()).isEqualTo(201);
    return new TestDriver(id, plate);
  }
}
