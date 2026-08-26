package com.openride.resilience;

/**
 * Marker for failures the retry contract classifies as retryable
 * (timeouts; 502/503/504 analogues). Everything else — definitive 4xx,
 * plain 500, breaker-open, pool-saturation — is deliberately NOT retryable
 * (retrying a 402 is abuse, not resilience).
 */
public interface RetryableFailure { }
