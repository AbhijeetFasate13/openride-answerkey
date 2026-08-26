package com.openride.payment.adapter;

import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 2–30 s latency, always succeeds — resilience fodder for guide 085. */
@Component
public class SlowMockAdapter extends ReliableMockAdapter {

  public SlowMockAdapter(PspTruthLog truth,
      @Value("${psp.mock.flaky.timeout-pct:0}") double t,
      @Value("${psp.mock.flaky.duplicate-pct:0}") double d,
      @Value("${psp.mock.flaky.unknown-state-pct:0}") double u,
      @Value("${psp.mock.flaky.error5xx-pct:0}") double e) {
    super(truth, t, d, u, e);
  }

  @Override public String name() { return "slow"; }

  volatile long latencyMinMs = 2000;
  volatile long latencyMaxMs = 30000;

  public void applyLatency(long minMs, long maxMs) {
    this.latencyMinMs = minMs;
    this.latencyMaxMs = Math.max(minMs, maxMs);
  }

  /** null ⇒ interrupted before deciding (caller gave up; nothing recorded). */
  @Override Recorded decideFirstOutcome(String op, UUID paymentId) {
    long span = latencyMaxMs - latencyMinMs;
    try {
      Thread.sleep(latencyMinMs + (long) (Math.random() * span));
    } catch (InterruptedException ignored) {
      return null;
    }
    return super.decideFirstOutcome(op, paymentId);
  }
}
