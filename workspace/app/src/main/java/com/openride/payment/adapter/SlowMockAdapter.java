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

  @Override Recorded decideFirstOutcome(String op, UUID paymentId) {
    try { Thread.sleep(2000 + (long) (Math.random() * 28000)); }
    catch (InterruptedException ignored) { }
    return super.decideFirstOutcome(op, paymentId);
  }
}
