package com.openride.resilience;

import com.openride.payment.adapter.PaymentAdapter;
import java.util.Map;
import java.util.concurrent.Callable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * The one place outbound PSP calls cross: retry(breaker(timeout(bulkhead(call)))).
 * Breaker observes every underlying attempt (A-859); breaker-open and
 * pool-saturation fail fast WITHOUT counting as dependency failures (nothing
 * was attempted) and are NOT retried in-process — the caller retries with the
 * same idempotency key later, which is what guide 080 convergence needs.
 */
@Service
public class ResilientPsp {

  private final PaymentAdapter adapter;
  private final RetryPolicy retry;
  private final TimeoutExecutor timeouts = new TimeoutExecutor();
  private final Bulkheads bulkheads;
  private final ResilienceMetrics metrics;
  private final long authorizeBudgetMs;
  private final long captureBudgetMs;
  private final long refundBudgetMs;

  public ResilientPsp(Map<String, PaymentAdapter> adapters,
      @Value("${psp.mock.profile:flaky}") String profile,
      RetryPolicy retry, Bulkheads bulkheads, ResilienceMetrics metrics,
      @Value("${resilience.timeout.psp.authorize-ms:3000}") long authorizeBudgetMs,
      @Value("${resilience.timeout.psp.capture-ms:5000}") long captureBudgetMs,
      @Value("${resilience.timeout.psp.refund-ms:5000}") long refundBudgetMs) {
    this.adapter = adapters.values().stream()
        .filter(a -> a.name().equalsIgnoreCase(profile))
        .findFirst()
        .orElseThrow(() -> new IllegalStateException(
            "no PSP adapter named '" + profile + "'; have "
                + adapters.values().stream().map(PaymentAdapter::name).toList()));
    this.retry = retry;
    this.bulkheads = bulkheads;
    this.metrics = metrics;
    this.authorizeBudgetMs = authorizeBudgetMs;
    this.captureBudgetMs = captureBudgetMs;
    this.refundBudgetMs = refundBudgetMs;
  }

  public PaymentAdapter.AuthResult authorizeOp(java.util.UUID paymentId, long amountMinor,
      String key) {
    return op("authorize", authorizeBudgetMs,
        () -> adapter.authorize(paymentId, amountMinor, key));
  }

  public PaymentAdapter.CaptureResult captureOp(java.util.UUID paymentId, long amountMinor,
      String key) {
    return op("capture", captureBudgetMs,
        () -> adapter.capture(paymentId, amountMinor, key));
  }

  public PaymentAdapter.RefundResult refundOp(java.util.UUID paymentId, long amountMinor,
      String key) {
    return op("refund", refundBudgetMs,
        () -> adapter.refund(paymentId, amountMinor, key));
  }

  public String adapterName() { return adapter.name(); }

  <T> T op(String opName, long budgetMs, Callable<T> work) {
    return retry.attempt(() -> {
      CircuitBreaker cb = metrics.breaker("psp");
      if (!cb.tryAcquire()) throw new BreakerOpenException("psp");
      try {
        T r = timeouts.call(bulkheads.pool(Bulkheads.PAYMENTS), opName, budgetMs, work);
        cb.record(true);
        return r;
      } catch (TimeoutExecutor.DeadlineExceededException | PoolSaturatedException e) {
        throw e;                                   // dependency never attempted
      } catch (RuntimeException e) {
        cb.record(false);                          // real attempt failed
        throw e;
      }
    });
  }
}
