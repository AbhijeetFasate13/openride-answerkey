package com.openride.resilience;

/**
 * OUR side gave up waiting (client-budget timeout). Unlike the mock's
 * wire-loss timeout the PSP outcome here is UNKNOWN — the work may still be
 * running remotely. Same-key retry remains safe: guide 080's idempotency-key
 * machinery makes the effect land exactly once either way (A-859/A-861).
 * Retryable per contract ("timeouts").
 */
public class PspCallTimeoutException extends RuntimeException implements RetryableFailure {
  public PspCallTimeoutException(String op, long waitedMs) {
    super(op + " exceeded caller budget after " + waitedMs + "ms");
  }
}
