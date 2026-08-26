package com.openride.resilience;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class RetryPolicyTest {

  /** Collects requested sleeps instead of sleeping; replays canned failures. */
  static class ScriptedSleeper implements RetryPolicy.Sleeper {
    final List<Long> sleeps = new ArrayList<>();
    @Override public void sleep(long ms) { sleeps.add(ms); }
  }

  static RuntimeException timeout() { return new PspCallTimeoutException("op", 1); }

  @Test
  void retriesOnlyRetryableFailures_upToThreeTotalAttempts() {
    ScriptedSleeper s = new ScriptedSleeper();
    RetryPolicy p = new RetryPolicy(3, 100, RetryPolicy.Jitter.FULL, s);
    int[] calls = {0};
    String out = p.attempt(() -> {
      calls[0]++;
      if (calls[0] < 3) throw timeout();
      return "ok";
    });
    assertThat(out).isEqualTo("ok");
    assertThat(calls[0]).isEqualTo(3);              // 1 initial + 2 retries
    assertThat(s.sleeps).hasSize(2);                // sleep after 1st and 2nd fail
    assertThat(s.sleeps.get(0)).isBetween(0L, 99L); // FULL jitter U[0,100)
    assertThat(s.sleeps.get(1)).isBetween(0L, 199L);// U[0,200)
  }

  @Test
  void nonRetryableFailure_throwsImmediately_zeroRetries() {
    ScriptedSleeper s = new ScriptedSleeper();
    RetryPolicy p = new RetryPolicy(3, 100, RetryPolicy.Jitter.FULL, s);
    int[] calls = {0};
    assertThatThrownBy(() -> p.attempt(() -> {
      calls[0]++;
      throw new IllegalStateException("402-style definitive refusal");
    })).isInstanceOf(IllegalStateException.class);
    assertThat(calls[0]).isEqualTo(1);
    assertThat(s.sleeps).isEmpty();
  }

  @Test
  void exhaustedRetries_rethrowsLast() {
    RetryPolicy p = new RetryPolicy(3, 10, RetryPolicy.Jitter.NONE,
        ms -> { });
    int[] calls = {0};
    assertThatThrownBy(() -> p.attempt(() -> {
      calls[0]++;
      throw timeout();
    })).isInstanceOf(PspCallTimeoutException.class);
    assertThat(calls[0]).isEqualTo(3);
  }

  @Test
  void parentDeadlineCapsRetries_noSleepBeyondBudget() {
    ScriptedSleeper s = new ScriptedSleeper();
    RetryPolicy p = new RetryPolicy(3, 500, RetryPolicy.Jitter.NONE, s);
    Deadline.set(System.currentTimeMillis() + 120);   // tiny propagated budget
    try {
      int[] calls = {0};
      assertThatThrownBy(() -> p.attempt(() -> {
        calls[0]++;
        throw timeout();
      })).isInstanceOf(PspCallTimeoutException.class);
      // After attempt 1 the 500ms backoff cannot fit in ~120ms left → stop.
      assertThat(calls[0]).isEqualTo(1);
    } finally {
      Deadline.clear();
    }
  }

  @Test
  void backoffBounds_doubleEachTime_fixedJitterIsHalf_forStormDemo() {
    ScriptedSleeper s = new ScriptedSleeper();
    RetryPolicy fixed = new RetryPolicy(3, 100, RetryPolicy.Jitter.FIXED, s);
    long b1 = fixed.backoffBound(1);
    long b2 = fixed.backoffBound(2);
    assertThat(b1).isEqualTo(100);
    assertThat(b2).isEqualTo(200);
    assertThat(fixed.draw(b1)).isEqualTo(50);         // lockstep stampede mode
  }
}
