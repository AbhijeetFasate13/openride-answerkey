package com.openride.trip.fsm;

public class IdempotencyMismatchException extends RuntimeException {
  public final String key;

  public IdempotencyMismatchException(String key) {
    super("idempotency key reused with different request: " + key);
    this.key = key;
  }
}
