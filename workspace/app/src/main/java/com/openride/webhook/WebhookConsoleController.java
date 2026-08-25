package com.openride.webhook;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** DLQ console (list / inspect / replay) + fake merchant receiver with
 *  configurable behavior for drills and ITs. */
@RestController
public class WebhookConsoleController {

  private final WebhookSenderService sender;
  private final org.springframework.jdbc.core.JdbcTemplate jdbc;
  final List<Map<String, Object>> received = new CopyOnWriteArrayList<>();
  volatile String behavior = "ok"; // ok | error_500 | timeout | duplicate

  public WebhookConsoleController(WebhookSenderService sender,
      org.springframework.jdbc.core.JdbcTemplate jdbc) {
    this.sender = sender;
    this.jdbc = jdbc;
  }

  // ---------- DLQ console ----------
  @GetMapping("/api/v1/webhooks/dlq")
  public List<Map<String, Object>> list() {
    return jdbc.queryForList("SELECT id, event_id, event_type, endpoint, payload, "
        + "attempt_count, last_error, created_at FROM webhook_deliveries "
        + "WHERE status='DLQ' ORDER BY created_at DESC");
  }

  @GetMapping("/api/v1/webhooks/dlq/{id}")
  public Map<String, Object> inspect(@PathVariable UUID id) {
    return jdbc.queryForMap("SELECT * FROM webhook_deliveries WHERE id = ?", id);
  }

  @PostMapping("/api/v1/webhooks/dlq/{id}/replay")
  public Map<String, Object> replay(@PathVariable UUID id) {
    jdbc.update("UPDATE webhook_deliveries SET status='PENDING', attempt_count=0, "
        + "next_retry_at=now() WHERE id=?", id);
    return Map.of("replayed", id.toString());
  }

  // ---------- fake merchant receiver ----------
  @PostMapping("/api/v1/mock-merchant/config")
  public Map<String, Object> configure(@RequestBody Map<String, String> body) {
    behavior = body.getOrDefault("behavior", "ok");
    return Map.of("behavior", behavior);
  }

  @GetMapping("/api/v1/mock-merchant/received")
  public List<Map<String, Object>> received() { return received; }

  @PostMapping("/api/v1/mock-merchant/hook")
  public ResponseEntity<String> hook(
      @RequestHeader(value = "X-OpenRide-Signature", required = false) String sig,
      @RequestHeader(value = "X-OpenRide-Timestamp", required = false) String ts,
      @RequestBody String body) throws InterruptedException {
    if (!"ok".equals(behavior)) {
      received.add(Map.of("body", body, "sig", sig == null ? "" : sig,
          "behavior_at_receipt", behavior));
    }
    switch (behavior) {
      case "error_500" -> { return ResponseEntity.status(500).body("nope"); }
      case "timeout" -> { Thread.sleep(8000); return ResponseEntity.ok("late"); }
      case "duplicate" -> {
        Thread.sleep(50);
        return ResponseEntity.ok("dup");
      }
      default -> {
        boolean valid = ts != null && sig != null
            && sender.verifyAtReceiver("whsec_dev_080", ts, sig, body);
        received.add(Map.of("body", body, "sig_valid", valid));
        return ResponseEntity.ok("received");
      }
    }
  }

  @GetMapping("/api/v1/mock-merchant/behavior")
  public Map<String, String> getBehavior() { return Map.of("behavior", behavior); }

  @SuppressWarnings("unused")
  private void touch(HttpStatus s) { }
}
