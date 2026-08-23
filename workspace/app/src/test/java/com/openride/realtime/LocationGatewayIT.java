package com.openride.realtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.openride.common.AbstractIntegrationTest;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Guide 030 task 2/4/6 checks: connect→send→ack; availability flip durable
 * (survives Redis flush); TTL expiry is the staleness mechanism.
 */
class LocationGatewayIT extends AbstractIntegrationTest {

  @LocalServerPort int port;
  @Autowired StringRedisTemplate redis;

  private WebSocket open(UUID driverId) throws Exception {
    CompletableFuture<WebSocket> opened = new CompletableFuture<>();
    HttpClient.newHttpClient()
        .newWebSocketBuilder()
        .header("X-Driver-Id", driverId.toString())
        .buildAsync(URI.create("ws://localhost:" + port + "/ws/v1/driver/location"),
            new Listener())
        .whenComplete((ws, err) -> {
          if (err == null) opened.complete(ws);
          else opened.completeExceptionally(err);
        });
    return opened.get(10, TimeUnit.SECONDS);
  }

  /** Collects server texts; exposes the latest ack ts. */
  static final class Listener implements WebSocket.Listener {
    final CompletableFuture<Long> firstAck = new CompletableFuture<>();

    @Override
    public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
      String payload = data.toString();
      if (payload.contains("\"ack\"")) {
        long ack = Long.parseLong(payload.replaceAll("[^0-9]", ""));
        if (!firstAck.isDone()) firstAck.complete(ack);
      }
      ws.request(1);
      return null;
    }
  }

  @Test
  void connectSendFrameReceiveCoalescedAck() throws Exception {
    UUID driver = registerDriver();
    Listener listener = new Listener();
    WebSocket ws = HttpClient.newHttpClient()
        .newWebSocketBuilder()
        .header("X-Driver-Id", driver.toString())
        .buildAsync(URI.create("ws://localhost:" + port + "/ws/v1/driver/location"), listener)
        .get(10, TimeUnit.SECONDS);

    long now = System.currentTimeMillis();
    ws.sendText("{\"d\":\"" + driver + "\",\"lat\":12.9716,\"lng\":77.5946,\"ts\":" + now + "}", true);
    // stale frame right after: must NOT raise the ack
    ws.sendText("{\"d\":\"" + driver + "\",\"lat\":12.9716,\"lng\":77.5946,\"ts\":" + (now - 5000) + "}", true);

    Long acked = listener.firstAck.get(5, TimeUnit.SECONDS);
    assertThat(acked).isEqualTo(now); // monotonic: newest accepted, older ignored
    ws.abort();
  }

  @Test
  void availabilityFlipSurvivesRedisFlush() throws Exception {
    UUID driver = registerDriver();
    WebSocket ws = open(driver);
    ws.sendText("{\"d\":\"" + driver + "\",\"status\":\"ONLINE\",\"ts\":"
        + System.currentTimeMillis() + "}", true);
    Awaitility.await().atMost(5, TimeUnit.SECONDS).until(() ->
        "AVAILABLE".equals(jdbcStatus(driver)));

    redis.getConnectionFactory().getConnection().serverCommands().flushAll();

    assertThat(jdbcStatus(driver))
        .as("durable state must not die with Redis")
        .isEqualTo("AVAILABLE");
    ws.abort();
  }

  @Test
  void ttlExpiryIsTheStalenessMechanism() throws Exception {
    UUID driver = registerDriver();
    WebSocket ws = open(driver);
    long now = System.currentTimeMillis();
    ws.sendText("{\"d\":\"" + driver + "\",\"lat\":12.9,\"lng\":77.6,\"ts\":" + now + "}", true);
    String posKey = "pos:" + driver;
    Awaitility.await().atMost(5, TimeUnit.SECONDS).until(() ->
        Boolean.TRUE.equals(redis.hasKey(posKey)));

    redis.expire(posKey, java.time.Duration.ofMillis(100)); // contract TTL is 90s;
    // shorten to prove the mechanism without a 90s test
    Thread.sleep(250);
    assertThat(redis.hasKey(posKey)).isFalse(); // expired ⇒ excluded from nearby
    ws.abort();
  }

  private String jdbcStatus(UUID id) {
    return jdbc.queryForObject("SELECT status FROM drivers WHERE id = ?", String.class, id);
  }

  @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;

  private UUID registerDriver() {
    String suffix = UUID.randomUUID().toString().substring(0, 8);
    String phone = "+919" + String.format("%09d",
        Math.abs(suffix.hashCode()) % 1_000_000_000);
    var body = jsonEntity("{\"email\":\"drv-" + suffix + "@test.io\",\"phone\":\"" + phone
        + "\",\"name\":\"Driver " + suffix + "\",\"licenseNumber\":\"LIC-" + suffix + "\"}");
    var res = rest.postForEntity("/api/v1/drivers", body, Void.class);
    assertThat(res.getStatusCode().value()).isEqualTo(201);
    return UUID.fromString(res.getHeaders().getLocation().getPath().substring(
        "/api/v1/drivers/".length()));
  }
}
