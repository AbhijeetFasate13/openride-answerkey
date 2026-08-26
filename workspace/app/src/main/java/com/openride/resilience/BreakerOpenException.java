package com.openride.resilience;

/** The breaker is OPEN (or another caller owns the HALF_OPEN probe). */
public class BreakerOpenException extends RuntimeException {
  public BreakerOpenException(String dependency) {
    super("circuit breaker OPEN for " + dependency + "; failing fast");
  }
}
