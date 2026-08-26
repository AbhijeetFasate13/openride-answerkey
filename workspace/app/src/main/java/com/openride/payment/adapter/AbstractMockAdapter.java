package com.openride.payment.adapter;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;

/**
 * Shared machinery for mock PSPs: idempotent outcome memory (same key ⇒ same
 * true outcome, replayed verbatim) + truth logging. Deterministic behaviors
 * driven by injected percentages (0..100).
 */
abstract class AbstractMockAdapter implements PaymentAdapter, TunablePsp {

  final PspTruthLog truth;
  volatile double timeoutPct, duplicatePct, unknownStatePct, err5xxPct;
  // key -> first TRUE outcome; duplicates replay it instead of re-deciding.
  final Map<String, Recorded> memory = new ConcurrentHashMap<>();

  record Recorded(Kind kind, String pspRef) {}

  AbstractMockAdapter(PspTruthLog truth,
      @Value("${psp.mock.flaky.timeout-pct:0}") double timeoutPct,
      @Value("${psp.mock.flaky.duplicate-pct:0}") double duplicatePct,
      @Value("${psp.mock.flaky.unknown-state-pct:0}") double unknownStatePct,
      @Value("${psp.mock.flaky.error5xx-pct:0}") double error5xxPct) {
    this.truth = truth;
    this.timeoutPct = timeoutPct;
    this.duplicatePct = duplicatePct;
    this.unknownStatePct = unknownStatePct;
    this.err5xxPct = error5xxPct;
  }

  /** Decide the TRUE outcome for a fresh key. Implement per profile. */
  abstract Recorded decideFirstOutcome(String op, UUID paymentId);

  /** Wrap a decision into the op-specific result. */
  abstract Object toResult(String op, Kind kind, String pspRef);

  /**
   * Decision happens OUTSIDE any lock (it may sleep for seconds); the
   * idempotency memory uses putIfAbsent so a FRESH key's first decision wins
   * even under truly-concurrent duplicates. Same-key retries always observe
   * the remembered outcome (M-2/M-3 backbone).
   */
  @SuppressWarnings("unchecked")
  <T> T execute(String op, UUID paymentId, long amountMinor, String key) {
    Recorded rec = null;
    boolean replayAfterUnknown = false;
    Recorded existing = memory.get(key);
    if (existing == null) {
      rec = decideFirstOutcome(op, paymentId);
      if (rec == null) {
        // Worker was interrupted mid-decision (caller budget expired): no
        // outcome was ever recorded PSP-side, so nothing to remember.
        truth.record(op, paymentId, key, "INTERRUPTED", null);
        throw new com.openride.resilience.PspCallTimeoutException(
            op, System.currentTimeMillis());
      }
      existing = memory.putIfAbsent(key, rec);        // first decision wins
      if (existing != null) rec = existing;
    }
    if (existing != null) {
      if (existing.kind() == Kind.TIMEOUT || existing.kind() == Kind.UNKNOWN_STATE) {
        // Inquiry-after-timeout returns the TRUE outcome: the operation DID
        // complete PSP-side. This is what makes same-key retries converge (M-3).
        rec = new Recorded(Kind.SUCCESS, existing.pspRef());
        replayAfterUnknown = true;
      } else {
        rec = existing;
      }
    }
    Kind observed = rec.kind();
    boolean echoedTwice = rec.kind() == Kind.SUCCESS && !replayAfterUnknown
        && roll(duplicatePct);
    if (echoedTwice && op.equals("capture")) {
      truth.record(op + ":wire-duplicate", paymentId, key, "SUCCESS", rec.pspRef());
    }
    truth.record(op, paymentId, key,
        replayAfterUnknown ? "SUCCESS_REPLAY" : rec.kind().name(), rec.pspRef());
    return (T) toResult(op, observed, rec.pspRef());
  }

  boolean roll(double pct) {
    return Math.random() * 100 < pct;
  }

  /** Runtime profile flip for resilience drills (guide 085 evidence). */
  public void applyKnobs(double timeoutPct, double duplicatePct,
      double unknownStatePct, double err5xxPct) {
    this.timeoutPct = timeoutPct;
    this.duplicatePct = duplicatePct;
    this.unknownStatePct = unknownStatePct;
    this.err5xxPct = err5xxPct;
  }

  static String ref(UUID paymentId, String op) {
    return paymentId + ":" + op + ":" + UUID.randomUUID().toString().substring(0, 8);
  }
}
