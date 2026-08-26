package com.openride.resilience;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Retry policy parameters from configuration (contract §3 defaults). */
@Configuration
public class ResilienceConfig {

  @Bean
  public RetryPolicy retryPolicy(
      @Value("${resilience.retry.max-attempts:3}") int maxAttempts,
      @Value("${resilience.retry.base-ms:100}") long baseMs,
      @Value("${resilience.retry.jitter:FULL}") RetryPolicy.Jitter jitter) {
    return new RetryPolicy(maxAttempts, baseMs, jitter);
  }
}
