package com.openride.webhook;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

/**
 * Outbound webhook sender: contract retry schedule 0s/1m/5m/30m/2h/6h/24h →
 * DLQ. Delays configurable in ms for tests (webhook.retry.delays-ms).
 */
@Service
public class WebhookSenderService {

  private final JdbcTemplate jdbc;
  private final RestClient http = RestClient.create();
  private final String secret;
  private final List<Long> delaysMs;
  private final int maxAttempts;

  public WebhookSenderService(JdbcTemplate jdbc,
      @Value("${webhook.secret:whsec_dev_080}") String secret,
      @Value("${webhook.retry.delays-ms:0,60000,300000,1800000,7200000,21600000,86400000}")
      List<Long> delaysMs) {
    this.jdbc = jdbc;
    this.secret = secret;
    this.delaysMs = delaysMs;
    this.maxAttempts = delaysMs.size();
  }

  public UUID enqueue(UUID eventId, String eventType, String endpoint, String payload) {
    UUID id = UUID.randomUUID();
    jdbc.update("INSERT INTO webhook_deliveries (id, event_id, event_type, endpoint, payload) "
        + "VALUES (?, ?, ?, ?, ?)", id, eventId, eventType, endpoint, payload);
    return id;
  }

  @Scheduled(fixedDelayString = "${webhook.sweep-ms:1000}")
  public void sweep() {
    List<UUID> due = jdbc.queryForList(
        "SELECT id FROM webhook_deliveries WHERE status = 'PENDING' AND next_retry_at <= now() "
        + "ORDER BY created_at LIMIT 50", UUID.class);
    for (UUID id : due) {
      attempt(id);
    }
  }

  void attempt(UUID id) {
    Map<String, Object> row = jdbc.queryForMap(
        "SELECT event_id, event_type, endpoint, payload, attempt_count FROM webhook_deliveries "
        + "WHERE id = ? FOR UPDATE", id);
    String body = (String) row.get("payload");
    String ts = String.valueOf(Instant.now().getEpochSecond());
    try {
      http.post().uri((String) row.get("endpoint"))
          .contentType(MediaType.APPLICATION_JSON)
          .header("X-OpenRide-Timestamp", ts)
          .header("X-OpenRide-Signature", WebhookSigner.sign(secret, ts, body))
          .body(body).retrieve().toBodilessEntity();
      jdbc.update("UPDATE webhook_deliveries SET status='DELIVERED', last_error=NULL WHERE id=?", id);
    } catch (Exception e) {
      int attempts = ((Number) row.get("attempt_count")).intValue() + 1;
      String err = e.getMessage() == null ? e.toString() : e.getMessage();
      if (attempts >= maxAttempts) {
        jdbc.update("UPDATE webhook_deliveries SET status='DLQ', attempt_count=?, "
            + "last_error=? WHERE id=?", attempts, abbrev(err), id);
      } else {
        long delay = delaysMs.get(attempts);
        jdbc.update("UPDATE webhook_deliveries SET attempt_count=?, last_error=?, "
            + "next_retry_at = now() + make_interval(secs => ?::double precision / 1000.0) "
            + "WHERE id=?", attempts, abbrev(err),
            Duration.ofMillis(delay).toSeconds() * 1000.0, id);
      }
    }
  }

  public boolean verifyAtReceiver(String secret, String ts, String sig, String body) {
    return WebhookSigner.sign(secret, ts, body).equals(sig)
        && Math.abs(Instant.now().getEpochSecond() - Long.parseLong(ts)) <= 300;
  }

  private static String abbrev(String s) { return s.length() > 380 ? s.substring(0, 380) : s; }
}
