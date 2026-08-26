package com.openride.resilience;

import java.util.ArrayDeque;

/**
 * Contract §3 breaker, per dependency: OPEN after ≥50% failures over ≥20 calls
 * in a sliding outcome window; HALF_OPEN admits exactly ONE probe after 30s
 * open — success re-CLOSEs (window reset), failure re-OPENs (timer reset).
 * Everything else fails fast without touching the dependency.
 *
 * Synchronized internals: contention here is negligible vs network calls and
 * it keeps the state machine trivially race-free (concurrent-probe proof is
 * unit-tested via single-flight permit).
 */
public class CircuitBreaker {

  public enum State { CLOSED, OPEN, HALF_OPEN }

  private final String dependency;
  private final int minCalls;
  private final double failureRatio;
  private final long openMillis;
  private final LongSupplier clock;
  private final Listener events;

  private final ArrayDeque<Boolean> outcomes = new ArrayDeque<>();
  private static final int WINDOW_CAP = 64;

  private State state = State.CLOSED;
  private long openedAt = 0;
  private boolean probePermitIssued = false;

  public interface LongSupplier { long now(); }

  /** Transition observer — wires to Micrometer counters (ResilienceMetrics). */
  public interface Listener {
    void onTransition(String dependency, State from, State to);
    void onOutcomeRecorded(String dependency, boolean success);
  }

  public CircuitBreaker(String dependency, int minCalls, double failureRatio,
      long openMillis, LongSupplier clock, Listener events) {
    this.dependency = dependency;
    this.minCalls = minCalls;
    this.failureRatio = failureRatio;
    this.openMillis = openMillis;
    this.clock = clock;
    this.events = events;
  }

  /** May throw {@link BreakerOpenException}; returns a probe permit or null-ish ok. */
  public synchronized boolean tryAcquire() {
    switch (state) {
      case CLOSED -> { return true; }
      case OPEN -> {
        if (clock.now() - openedAt >= openMillis) {
          transition(State.HALF_OPEN);
          probePermitIssued = false;
          return acquireProbe();
        }
        return false;
      }
      case HALF_OPEN -> { return acquireProbe(); }
    }
    return false;
  }

  private boolean acquireProbe() {
    if (probePermitIssued) return false;
    probePermitIssued = true;
    return true;
  }

  /** Record one real dependency outcome (every retry ATTEMPT counts, A-859). */
  public synchronized void record(boolean success) {
    events.onOutcomeRecorded(dependency, success);
    if (state == State.HALF_OPEN) {
      probePermitIssued = false;
      if (success) {
        outcomes.clear();
        transition(State.CLOSED);
      } else {
        openedAt = clock.now();
        transition(State.OPEN);
      }
      return;
    }
    if (state != State.CLOSED) return;                 // stale late outcome
    outcomes.addLast(success);
    while (outcomes.size() > WINDOW_CAP) outcomes.removeFirst();
    if (outcomes.size() >= minCalls && failureRatioOf() >= failureRatio) {
      openedAt = clock.now();
      transition(State.OPEN);
    }
  }

  private double failureRatioOf() {
    long fails = outcomes.stream().filter(b -> !b).count();
    return (double) fails / outcomes.size();
  }

  public synchronized State state() { return state; }

  public String dependency() { return dependency; }

  private void transition(State to) {
    State from = state;
    if (from == to) return;
    state = to;
    events.onTransition(dependency, from, to);
  }
}
