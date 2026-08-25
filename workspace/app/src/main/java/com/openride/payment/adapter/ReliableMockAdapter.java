package com.openride.payment.adapter;

import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Always succeeds, 50 ms latency. */
@Component
public class ReliableMockAdapter extends AbstractMockAdapter implements PaymentAdapter {

  public ReliableMockAdapter(PspTruthLog truth,
      @Value("${psp.mock.flaky.timeout-pct:0}") double t,
      @Value("${psp.mock.flaky.duplicate-pct:0}") double d,
      @Value("${psp.mock.flaky.unknown-state-pct:0}") double u,
      @Value("${psp.mock.flaky.error5xx-pct:0}") double e) {
    super(truth, t, d, u, e);
  }

  @Override public String name() { return "reliable"; }

  @Override Recorded decideFirstOutcome(String op, UUID paymentId) {
    try { Thread.sleep(50); } catch (InterruptedException ignored) { }
    return new Recorded(Kind.SUCCESS, ref(paymentId, op));
  }

  @Override Object toResult(String op, Kind kind, String pspRef) {
    return switch (op) {
      case "authorize" -> new AuthResult(kind, pspRef, null);
      case "capture" -> new CaptureResult(kind, pspRef, null);
      default -> new RefundResult(kind, pspRef, null);
    };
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
}
