package com.openride.payment.adapter;

import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

/**
 * Configurable misbehavior: timeouts (no answer — charge MAY have happened),
 * duplicate responses, unknown-state errors, random 5xx. Percentages via
 * psp.mock.flaky.* (0..100). Timeouts are the M-3 forcing problem: the PSP
 * records SUCCESS truth-side while the caller saw nothing.
 */
@Component
@Primary
public class FlakyMockAdapter extends AbstractMockAdapter implements PaymentAdapter {

  public FlakyMockAdapter(PspTruthLog truth,
      @Value("${psp.mock.flaky.timeout-pct:30}") double t,
      @Value("${psp.mock.flaky.duplicate-pct:10}") double d,
      @Value("${psp.mock.flaky.unknown-state-pct:10}") double u,
      @Value("${psp.mock.flaky.error5xx-pct:20}") double e) {
    super(truth, t, d, u, e);
  }

  @Override public String name() { return "flaky"; }

  @Override Recorded decideFirstOutcome(String op, UUID paymentId) {
    if (roll(err5xxPct)) return new Recorded(Kind.REJECTED_5XX, null);
    if (roll(unknownStatePct)) return new Recorded(Kind.UNKNOWN_STATE, ref(paymentId, op));
    if (roll(timeoutPct)) {
      // PSP truth: the charge DID happen; caller will see a timeout.
      return new Recorded(Kind.TIMEOUT, ref(paymentId, op));
    }
    return new Recorded(Kind.SUCCESS, ref(paymentId, op));
  }

  /** Timeout/unknown-state surface to the caller as exceptions AFTER the
   *  truth log recorded success — the exact M-3 window. */
  @Override Object toResult(String op, Kind kind, String pspRef) {
    switch (kind) {
      case TIMEOUT -> throw new PspTimeoutException(op, pspRef);
      case UNKNOWN_STATE -> throw new PspUnknownStateException(op, pspRef);
      case REJECTED_5XX -> throw new PspRejectedException(op);
      default -> {
        return switch (op) {
          case "authorize" -> new AuthResult(kind, pspRef, null);
          case "capture" -> new CaptureResult(kind, pspRef, null);
          default -> new RefundResult(kind, pspRef, null);
        };
      }
    }
  }

  @Override public AuthResult authorize(UUID p, long a, String k) {
    return execute("authorize", p, a, k);
  }

  @Override public CaptureResult capture(UUID p, long a, String k) {
    return execute("capture", p, a, k);
  }

  @Override public RefundResult refund(UUID p, long a, String k) {
    return execute("refund", p, a, k);
  }

  public static class PspTimeoutException extends RuntimeException
      implements com.openride.resilience.RetryableFailure {
    public PspTimeoutException(String op, String ref) { super(op + " timed out; psp_ref=" + ref); }
  }
  public static class PspUnknownStateException extends RuntimeException {
    public PspUnknownStateException(String op, String ref) { super(op + " unknown state; psp_ref=" + ref); }
  }
  public static class PspRejectedException extends RuntimeException {
    public PspRejectedException(String op) { super(op + " rejected with 5xx"); }
  }
}
