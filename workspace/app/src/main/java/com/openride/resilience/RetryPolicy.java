package com.openride.resilience;

import java.util.concurrent.ThreadLocalRandom;

/**
 * Contract §3 retry: only retryable failures; exponential base 100ms ×2^n;
 * FULL jitter (sleep ~U[0, bound]); max 3 total attempts (1 + 2 retries);
 * never exceeding the parent deadline. FIXED/NONE jitter modes exist solely
 * to reproduce the synchronized-stampede failure for evidence graphs (task 3).
 */
public final class RetryPolicy {

  public enum Jitter { FULL, FIXED, NONE }

  private final int maxAttempts;
  private final long baseMs;
  private final Jitter jitter;
  private final Sleeper sleeper;

  public interface Sleeper { void sleep(long ms) throws InterruptedException; }

  public RetryPolicy(int maxAttempts, long baseMs, Jitter jitter) {
    this(maxAttempts, baseMs, jitter,
        ms -> Thread.sleep(ms));
  }

  RetryPolicy(int maxAttempts, long baseMs, Jitter jitter, Sleeper sleeper) {
    this.maxAttempts = maxAttempts;
    this.baseMs = baseMs;
    this.jitter = jitter;
    this.sleeper = sleeper;
  }

  public <T> T attempt(Call<T> call) {
    RuntimeException last = null;
    for (int attempt = 1; attempt <= maxAttempts; attempt++) {
      try {
        return call.run();
      } catch (RuntimeException e) {
        if (!(e instanceof RetryableFailure) || attempt == maxAttempts) {
          throw e;
        }
        last = e;
      }
      long bound = backoffBound(attempt);            // after failed attempt n
      long sleepMs = draw(bound);
      // Never burn the parent deadline on a sleep we can't afford:
      // keep at least one minimal next-call window before giving up.
      if (Deadline.remainingMillis() < sleepMs + 100) {
        throw last;
      }
      try {
        sleeper.sleep(sleepMs);
      } catch (InterruptedException ie) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("retry interrupted", ie);
      }
    }
    throw new IllegalStateException("unreachable");
  }

  /** Upper bound of the backoff window after the nth failed attempt. */
  public long backoffBound(int failedAttempt) {
    return baseMs * (1L << (failedAttempt - 1));     // 100, 200, ...
  }

  /** Full jitter: uniform in [0, bound). FIXED/NONE are evidence-only modes. */
  long draw(long bound) {
    return switch (jitter) {
      case FULL -> (long) (ThreadLocalRandom.current().nextDouble() * bound);
      case FIXED -> bound / 2;                        // lockstep stampede demo
      case NONE -> bound;
    };
  }

  @FunctionalInterface public interface Call<T> { T run(); }
}
