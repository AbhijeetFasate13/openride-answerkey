package com.openride.resilience;

/** Named bulkhead full — bounded queue rejected the task. Fail fast. */
public class PoolSaturatedException extends RuntimeException {
  public PoolSaturatedException(String pool) {
    super("bulkhead '" + pool + "' saturated; rejecting");
  }
}
