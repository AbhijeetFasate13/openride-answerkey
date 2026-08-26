package com.openride.resilience;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class CircuitBreakerTest {

  static CircuitBreaker breaker(AtomicLong clock) {
    return new CircuitBreaker("psp", 20, 0.5, 30_000,
        clock::get, new CircuitBreaker.Listener() {
          @Override public void onTransition(String d, CircuitBreaker.State f,
              CircuitBreaker.State t) { }
          @Override public void onOutcomeRecorded(String d, boolean s) { }
        });
  }

  @Test
  void belowMinCalls_neverOpens_evenAtHundredPercentFailures() {
    AtomicLong clock = new AtomicLong(0);
    CircuitBreaker cb = breaker(clock);
    for (int i = 0; i < 19; i++) cb.record(false);
    assertThat(cb.state()).isEqualTo(CircuitBreaker.State.CLOSED);
    assertThat(cb.tryAcquire()).isTrue();             // still letting calls through
  }

  @Test
  void fiftyPercentOverTwenty_opens() {
    AtomicLong clock = new AtomicLong(0);
    CircuitBreaker cb = breaker(clock);
    for (int i = 0; i < 10; i++) cb.record(true);
    for (int i = 0; i < 10; i++) cb.record(false);    // exactly 50% of 20
    assertThat(cb.state()).isEqualTo(CircuitBreaker.State.OPEN);
    assertThat(cb.tryAcquire()).isFalse();            // fail fast
  }

  @Test
  void openExpires_singleProbePermits_halfOpen() throws Exception {
    AtomicLong clock = new AtomicLong(0);
    CircuitBreaker cb = breaker(clock);
    for (int i = 0; i < 20; i++) cb.record(false);
    clock.set(29_999);
    assertThat(cb.tryAcquire()).isFalse();            // not yet
    clock.set(30_000);
    assertThat(cb.tryAcquire()).isTrue();             // THE probe (lazy transition)
    assertThat(cb.state()).isEqualTo(CircuitBreaker.State.HALF_OPEN);
    assertThat(cb.tryAcquire()).isFalse();            // everyone else fails fast
  }

  @Test
  void probeSuccess_closesAndResetsWindow_probeFailure_reopensWithFreshTimer()
      throws Exception {
    AtomicLong clock = new AtomicLong(0);
    CircuitBreaker cb = breaker(clock);
    for (int i = 0; i < 20; i++) cb.record(false);
    clock.set(30_000);
    assertThat(cb.tryAcquire()).isTrue();
    cb.record(true);
    assertThat(cb.state()).isEqualTo(CircuitBreaker.State.CLOSED);
    cb.record(false);                                 // fresh window: 1/1 = 100%…
    assertThat(cb.state()).isEqualTo(CircuitBreaker.State.CLOSED); // …but <20 calls

    // reopen path
    for (int i = 0; i < 19; i++) cb.record(false);    // 20 failures total ≥50%
    assertThat(cb.state()).isEqualTo(CircuitBreaker.State.OPEN);
    long reopenedAt = clock.get();
    clock.set(reopenedAt + 15_000);
    assertThat(cb.tryAcquire()).isFalse();            // timer RESET on re-open
    clock.set(reopenedAt + 30_000);
    assertThat(cb.tryAcquire()).isTrue();
    assertThat(cb.tryAcquire()).isFalse();
    cb.record(false);                                  // failed probe → back OPEN
    assertThat(cb.state()).isEqualTo(CircuitBreaker.State.OPEN);
  }

  @Test
  void concurrentHalfOpen_exactlyOneProbeWins() throws Exception {
    AtomicLong clock = new AtomicLong(0);
    CircuitBreaker cb = breaker(clock);
    for (int i = 0; i < 20; i++) cb.record(false);
    clock.set(30_000);
    ExecutorService pool = Executors.newFixedThreadPool(8);
    CountDownLatch start = new CountDownLatch(1);
    var futures = new java.util.ArrayList<Future<Boolean>>();
    for (int i = 0; i < 32; i++) {
      futures.add(pool.submit(() -> {
        start.await();
        return cb.tryAcquire();
      }));
    }
    start.countDown();
    int winners = 0;
    for (Future<Boolean> f : futures) {
      if (f.get(2, TimeUnit.SECONDS)) winners++;
    }
    pool.shutdownNow();
    assertThat(winners).isEqualTo(1);                 // single-flight probe
  }
}
