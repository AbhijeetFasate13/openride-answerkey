package com.openride.observability;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Component;

/**
 * Unified business metrics (guide 100 contract §3). Strong-ref map pattern
 * (F-070-06): Micrometer holds weak refs; we hold the atoms.
 */
@Component
public class BusinessMetrics {

  private final MeterRegistry registry;
  private final Map<String, AtomicLong> gauges = new ConcurrentHashMap<>();
  private final Map<String, Long> windows = new ConcurrentHashMap<>();

  public BusinessMetrics(MeterRegistry registry) {
    this.registry = registry;
    gauge("openride_trip_success_ratio");
    gauge("openride_payment_success_ratio");
    gauge("openride_driver_utilization_ratio");
    gauge("openride_match_latency_p99_ms");
    gauge("openride_analytics_freshness_p99_s");
    gauge("openride_error_budget_remaining_ratio");
  }

  private void gauge(String name) {
    registry.gauge(name, gauges.computeIfAbsent(name, k -> new AtomicLong(0)));
  }

  public void set(String name, double value) {
    gauges.get(name).set(Math.round(value * 10_000.0));
  }

  /** SLO window bookkeeping for burn-rate math (counters per SLI). */
  public void recordSloWindow(String sli, long totalRequests, long failedRequests) {
    String key = sli + ":" + System.currentTimeMillis() / 60_000; // per-minute buckets
    // compact model: keep last ratio only (recording rules do the real math in prod)
    windows.put(sli, failedRequests);
    windows.put(sli + ":total", totalRequests);
  }

  public long windowTotal(String sli) {
    return windows.getOrDefault(sli + ":total", 0L);
  }

  public long windowFailed(String sli) {
    return windows.getOrDefault(sli, 0L);
  }
}
