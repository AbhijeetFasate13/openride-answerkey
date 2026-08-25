package com.openride.payment.api;

import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/payments")
public class PaymentController {

  private final PaymentApiService api;

  public PaymentController(PaymentApiService api) { this.api = api; }

  public record CreateBody(UUID trip_id, Long amount_minor) {}

  @PostMapping
  public ResponseEntity<Map<String, Object>> create(
      @RequestBody CreateBody body,
      @RequestHeader(value = "Idempotency-Key", required = false) String key) {
    requireKey(key);
    if (body.amount_minor() == null || body.amount_minor() <= 0) {
      throw badRequest("amount_minor must be > 0");
    }
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(api.create(body.trip_id(), body.amount_minor(), key));
  }

  @PostMapping("/{id}/authorize")
  public Map<String, Object> authorize(@PathVariable UUID id,
      @RequestHeader(value = "Idempotency-Key", required = false) String key) {
    requireKey(key);
    return api.authorize(id, key);
  }

  @PostMapping("/{id}/capture")
  public Map<String, Object> capture(@PathVariable UUID id,
      @RequestHeader(value = "Idempotency-Key", required = false) String key) {
    requireKey(key);
    return api.capture(id, key);
  }

  public record RefundBody(Long amount_minor) {}

  @PostMapping("/{id}/refund")
  public ResponseEntity<Map<String, Object>> refund(@PathVariable UUID id,
      @RequestBody RefundBody body,
      @RequestHeader(value = "Idempotency-Key", required = false) String key) {
    requireKey(key);
    if (body.amount_minor() == null) throw badRequest("amount_minor required");
    return ResponseEntity.status(HttpStatus.ACCEPTED).body(api.refund(id, body.amount_minor(), key));
  }

  @GetMapping("/{id}")
  public Map<String, Object> get(@PathVariable UUID id) { return api.get(id); }

  private static void requireKey(String key) {
    if (key == null || key.isBlank()) throw badRequest("Idempotency-Key required");
  }

  private static ResponseStatusException badRequest(String msg) {
    return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg);
  }
}
