package com.openride.payment.api;

import com.openride.ledger.LedgerService;
import com.openride.payment.adapter.FlakyMockAdapter.PspTimeoutException;
import com.openride.payment.adapter.FlakyMockAdapter.PspUnknownStateException;
import com.openride.common.events.FaultInjector;
import com.openride.payment.fsm.IllegalPaymentTransitionException;
import com.openride.payment.fsm.PaymentFsmService;
import com.openride.payment.fsm.PaymentStatus;
import com.openride.resilience.BreakerOpenException;
import com.openride.resilience.PspCallTimeoutException;
import com.openride.resilience.PoolSaturatedException;
import com.openride.resilience.ResilientPsp;
import com.openride.resilience.TimeoutExecutor;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/**
 * Money operations: idempotent endpoints, attempt history, ledger writes in
 * the SAME transaction as state transitions (task 5), and the M-3 semantics —
 * a PSP timeout leaves our state untouched; retrying with the SAME key replays
 * the PSP's remembered outcome so capture/refund effects land exactly once.
 * Guide 085: adapter calls cross the resilience stack (timeout+retry+breaker
 * on a payments bulkhead); dependency-unavailable outcomes (breaker open, pool
 * saturated, deadline gone) fail fast WITHOUT poisoning payment state.
 */
@Service
public class PaymentApiService {

  private final JdbcTemplate jdbc;
  private final PaymentFsmService fsm;
  private final LedgerService ledger;
  private final ResilientPsp psp;
  private final TransactionTemplate tx;
  private final FaultInjector fsi;

  public PaymentApiService(JdbcTemplate jdbc, PaymentFsmService fsm,
      LedgerService ledger, ResilientPsp psp, TransactionTemplate tx,
      FaultInjector fsi) {
    this.jdbc = jdbc;
    this.fsm = fsm;
    this.ledger = ledger;
    this.psp = psp;
    this.tx = tx;
    this.fsi = fsi;
  }

  static long feeOf(long amountMinor) { return (amountMinor * 15 + 50) / 100; } // 15%, HALF-UP

  public Map<String, Object> create(UUID tripId, long amountMinor, String key) {
    UUID id = UUID.randomUUID();
    try {
      jdbc.update("INSERT INTO payments (id, trip_id, amount_minor, status, idempotency_key) "
              + "VALUES (?, ?, ?, 'CREATED', ?)", id, tripId, amountMinor, key);
    } catch (org.springframework.dao.DuplicateKeyException e) {
      UUID existing = jdbc.queryForObject(
          "SELECT id FROM payments WHERE idempotency_key = ?", UUID.class, key);
      return Map.of("payment_id", existing.toString(), "status",
          jdbc.queryForObject("SELECT status FROM payments WHERE id = ?", String.class, existing));
    }
    jdbc.update("INSERT INTO payment_transitions (id, payment_id, from_status, to_status, actor, idempotency_key) "
            + "VALUES (?, ?, NULL, 'CREATED', 'api', ?)", UUID.randomUUID(), id, key);
    return Map.of("payment_id", id.toString(), "status", "CREATED");
  }

  public Map<String, Object> authorize(UUID paymentId, String key) {
    require(paymentId);
    String before = statusOf(paymentId);
    recordAttempt(paymentId, "AUTHORIZE", key);
    try {
      psp.authorizeOp(paymentId, amountOf(paymentId), authKey(paymentId, key));
      fsi.boundary("post-authorize-pre-persist");
      if ("CREATED".equals(before)) {
        fsm.transit(paymentId, PaymentStatus.PROCESSING, "psp", key);
      }
      try {
        fsm.transit(paymentId, PaymentStatus.AUTHORIZED, "psp", key);
      } catch (IllegalPaymentTransitionException dup) {
        if (!"AUTHORIZED".equals(statusOf(paymentId))) throw dup;   // replay of done work
      }
      markAttempt(paymentId, key, "SUCCESS");
    } catch (BreakerOpenException | PoolSaturatedException
        | TimeoutExecutor.DeadlineExceededException e) {
      // Dependency UNAVAILABLE (not a payment decision): state untouched,
      // fail fast 503; same-key retry later converges normally.
      markAttempt(paymentId, key,
          e instanceof BreakerOpenException ? "BREAKER_OPEN"
              : e instanceof PoolSaturatedException ? "POOL_SATURATED" : "DEADLINE");
      throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
          "psp unavailable: " + e.getMessage());
    } catch (RuntimeException e) {
      boolean truthKnown = e instanceof PspTimeoutException
          || e instanceof PspUnknownStateException
          || e instanceof PspCallTimeoutException;
      safeTransit(paymentId, PaymentStatus.PROCESSING, key);        // money may have moved PSP-side
      if ("AUTHORIZED".equals(statusOf(paymentId))) {               // replay of done work
        markAttempt(paymentId, key, "SUCCESS");
        return Map.of("status", "AUTHORIZED");
      }
      if (!truthKnown || failedBefore(paymentId)) {
        markAttempt(paymentId, key, classify(e));
        try { fsm.transit(paymentId, PaymentStatus.FAILED, "psp", key); }
        catch (IllegalPaymentTransitionException ignored) { }
        throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
            "authorize failed: " + e.getMessage());
      }
      markAttempt(paymentId, key, "TIMEOUT");
      throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT,
          "authorize timed out; retry same key");
    }
    return Map.of("status", "AUTHORIZED");
  }

  public Map<String, Object> capture(UUID paymentId, String key) {
    require(paymentId);
    String ref = captureRef(paymentId, key);
    if (ledger.txnExists(ref)) {                                    // M-3 verbatim replay
      return Map.of("status", statusOf(paymentId), "ledger_txn_ids", List.of(ref));
    }
    recordAttempt(paymentId, "CAPTURE", key);
    try {
      psp.captureOp(paymentId, amountOf(paymentId), capAdapterKey(paymentId, key));
      fsi.boundary("post-capture-pre-persist");
      // Task 5: state change + ledger entries share ONE transaction.
      tx.executeWithoutResult(status -> {
        fsm.doTransit(paymentId, PaymentStatus.CAPTURED, "psp", key);
        postCaptureLedger(paymentId, ref);
      });
      markAttempt(paymentId, key, "SUCCESS");
    } catch (Exception e) {
      // 0) dependency UNAVAILABLE — no decision was made; state stays
      //    AUTHORIZED and a same-key retry later converges (never CAPTURE_FAILED)
      if (e instanceof BreakerOpenException || e instanceof PoolSaturatedException
          || e instanceof TimeoutExecutor.DeadlineExceededException) {
        markAttempt(paymentId, key,
            e instanceof BreakerOpenException ? "BREAKER_OPEN"
                : e instanceof PoolSaturatedException ? "POOL_SATURATED" : "DEADLINE");
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
            "psp unavailable: " + e.getMessage());
      }
      // 1) concurrent twin posted this exact txn — we ARE the duplicate (M-2)
      if (isUniqueRefViolation(e)) {
        markAttempt(paymentId, key, "DUPLICATE");
        return Map.of("status", "CAPTURED", "ledger_txn_ids", List.of(ref));
      }
      // 2) ledger wrote but response lost / state already ahead
      if (ledger.txnExists(ref)
          || PaymentStatus.CAPTURED.name().equals(statusOf(paymentId))) {
        markAttempt(paymentId, key, "SUCCESS");
        return Map.of("status", "CAPTURED", "ledger_txn_ids", List.of(ref));
      }
      // 3) PSP timeout/unknown: truth recorded (or caller budget expired),
      //    ours untouched; retry converges
      if (e instanceof PspTimeoutException || e instanceof PspUnknownStateException
          || e instanceof PspCallTimeoutException) {
        markAttempt(paymentId, key,
            e instanceof PspUnknownStateException ? "UNKNOWN_STATE" : "TIMEOUT");
        throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT,
            "capture timed out; retry same key");
      }
      // 4) genuine failure → CAPTURE_FAILED (retryable edge)
      markAttempt(paymentId, key, classify(e));
      safeTransit(paymentId, PaymentStatus.CAPTURE_FAILED, key);
      throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "capture failed");
    }
    return Map.of("status", "CAPTURED", "ledger_txn_ids", List.of(ref));
  }

  public Map<String, Object> refund(UUID paymentId, long amountMinor, String key) {
    require(paymentId);
    if (amountMinor <= 0 || amountMinor > amountOf(paymentId)) {
      throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "bad refund amount");
    }
    String ref = refundRef(paymentId, key);
    if (ledger.txnExists(ref)) {
      return Map.of("status", statusOf(paymentId));
    }
    recordAttempt(paymentId, "REFUND", key);
    try {
      psp.refundOp(paymentId, amountMinor, refAdapterKey(paymentId, key));
      fsi.boundary("post-refund-pre-persist");
      tx.executeWithoutResult(status -> {
        fsm.doTransit(paymentId, PaymentStatus.REFUND_PENDING, "psp", key);
        postRefundLedger(paymentId, ref, amountMinor);
        fsm.doTransit(paymentId, PaymentStatus.REFUNDED, "psp", key);     // A-803
      });
      markAttempt(paymentId, key, "SUCCESS");
    } catch (BreakerOpenException | PoolSaturatedException
        | TimeoutExecutor.DeadlineExceededException e) {
      markAttempt(paymentId, key,
          e instanceof BreakerOpenException ? "BREAKER_OPEN"
              : e instanceof PoolSaturatedException ? "POOL_SATURATED" : "DEADLINE");
      throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
          "psp unavailable: " + e.getMessage());
    } catch (PspTimeoutException | PspUnknownStateException | PspCallTimeoutException e) {
      markAttempt(paymentId, key,
          e instanceof PspUnknownStateException ? "UNKNOWN_STATE" : "TIMEOUT");
      throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT,
          "refund timed out; retry same key");
    }
    return Map.of("status", "REFUND_PENDING");                            // contract verbatim
  }

  public Map<String, Object> get(UUID paymentId) {
    require(paymentId);
    List<String> txns = jdbc.queryForList(
        "SELECT reference FROM ledger_transactions WHERE reference LIKE ? ORDER BY created_at",
        String.class, "pay_" + paymentId + ":%");
    List<Map<String, Object>> attempts = jdbc.queryForList(
        "SELECT kind, profile, outcome, psp_ref, detail, created_at FROM payment_attempts "
        + "WHERE payment_id = ? ORDER BY created_at", paymentId);
    return Map.of("status", statusOf(paymentId), "ledger_txn_ids", txns, "attempts", attempts);
  }

  // ---------- helpers ----------

  private void postCaptureLedger(UUID paymentId, String ref) {
    long amount = amountOf(paymentId);
    long fee = feeOf(amount);
    ledger.post(ref,
        "psp_clearing", "D", amount,
        "driver_payable", "C", amount - fee,
        "platform_revenue", "C", fee);
  }

  private void postRefundLedger(UUID paymentId, String ref, long amount) {
    long fee = feeOf(amount);
    ledger.post(ref,
        "platform_revenue", "D", fee,
        "driver_payable", "D", amount - fee,
        "refund_clearing", "C", amount);
  }

  void recordAttempt(UUID paymentId, String kind, String key) {
    jdbc.update("INSERT INTO payment_attempts (id, payment_id, kind, profile, request_key, outcome) "
            + "VALUES (?, ?, ?, ?, ?, 'PENDING')",
        UUID.randomUUID(), paymentId, kind, psp.adapterName(), key);
  }

  void markAttempt(UUID paymentId, String key, String outcome) {
    jdbc.update("UPDATE payment_attempts SET outcome = ?, psp_ref = COALESCE(psp_ref, outcome) "
            + "WHERE id = (SELECT id FROM payment_attempts WHERE payment_id = ? "
            + "AND request_key = ? AND outcome = 'PENDING' ORDER BY created_at DESC LIMIT 1)",
        outcome, paymentId, key);
  }

  private void safeTransit(UUID paymentId, PaymentStatus to, String key) {
    try { fsm.doTransit(paymentId, to, "psp", key); }
    catch (Exception ignored) { /* illegal from current state — fine */ }
  }

  private boolean failedBefore(UUID paymentId) {
    Integer n = jdbc.queryForObject("SELECT count(*) FROM payment_attempts "
        + "WHERE payment_id = ? AND outcome IN ('REJECTED_5XX','DUPLICATE')", Integer.class, paymentId);
    return n != null && n > 0;
  }

  private boolean isUniqueRefViolation(Throwable e) {
    Throwable t = e;
    while (t != null) {
      if (String.valueOf(t.getMessage()).contains("ledger_transactions_reference_key")) return true;
      t = t.getCause();
    }
    return false;
  }

  private static String classify(Throwable e) {
    if (e instanceof PspTimeoutException) return "TIMEOUT";
    if (e instanceof PspUnknownStateException) return "UNKNOWN_STATE";
    return "REJECTED_5XX";
  }

  private void require(UUID id) {
    if (!Boolean.TRUE.equals(jdbc.queryForObject(
        "SELECT EXISTS(SELECT 1 FROM payments WHERE id = ?)", Boolean.class, id))) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "payment not found");
    }
  }

  private long amountOf(UUID id) {
    return jdbc.queryForObject("SELECT amount_minor FROM payments WHERE id = ?", Long.class, id);
  }

  private String statusOf(UUID id) {
    return jdbc.queryForObject("SELECT status FROM payments WHERE id = ?", String.class, id);
  }

  String authKey(UUID id, String k) { return "auth:" + id + ":" + k; }
  String capAdapterKey(UUID id, String k) { return "cap:" + id + ":" + k; }
  String refAdapterKey(UUID id, String k) { return "ref:" + id + ":" + k; }
  String captureRef(UUID id, String k) { return "pay_" + id + ":capture:" + k; }
  String refundRef(UUID id, String k) { return "pay_" + id + ":refund:" + k; }
}
