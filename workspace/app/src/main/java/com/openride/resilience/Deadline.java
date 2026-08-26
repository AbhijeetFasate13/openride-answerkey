package com.openride.resilience;

/**
 * Guide 085 — deadline propagation (contract §3): every hop subtracts elapsed
 * time from its budget. The edge reads {@code X-Request-Deadline} (epoch ms);
 * missing it means a fresh default budget. Outbound calls compute
 * {@code min(opBudget, remainingParent)} and refuse to start when expired.
 */
public final class Deadline {

  public static final String HEADER = "X-Request-Deadline";

  private static final ThreadLocal<Long> CURRENT = new ThreadLocal<>();

  private Deadline() { }

  /** Install this request's absolute deadline; always paired with clear(). */
  public static void set(long epochMillis) { CURRENT.set(epochMillis); }

  /** Absolute epoch-millis deadline for the current request, or null. */
  public static Long current() { return CURRENT.get(); }

  public static void clear() { CURRENT.remove(); }

  /** Millis left on the propagated budget, or Long.MAX_VALUE if none. */
  public static long remainingMillis() {
    Long d = CURRENT.get();
    return d == null ? Long.MAX_VALUE : d - System.currentTimeMillis();
  }

  /** True when the propagated budget is already exhausted (<1ms left). */
  public static boolean expired() { return remainingMillis() <= 0; }
}
