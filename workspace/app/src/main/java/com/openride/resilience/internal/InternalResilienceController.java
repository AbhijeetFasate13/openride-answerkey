package com.openride.resilience.internal;

import com.openride.payment.adapter.TunablePsp;
import com.openride.payment.adapter.PaymentAdapter;
import com.openride.resilience.Bulkheads;
import com.openride.resilience.ResilienceMetrics;
import com.openride.resilience.SheddingFilter;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Evidence/control plane for guide-085 drills (profile flips, pool load,
 * breaker state). Disabled unless resilience.internal-enabled=true so it can
 * never exist in a real deployment posture.
 */
@RestController
@RequestMapping("/internal/resilience")
@ConditionalOnProperty(value = "resilience.internal-enabled", havingValue = "true")
public class InternalResilienceController {

  private final Map<String, PaymentAdapter> adapters;
  private final Bulkheads bulkheads;
  private final ResilienceMetrics metrics;
  private final SheddingFilter shedding;

  public InternalResilienceController(Map<String, PaymentAdapter> adapters,
      Bulkheads bulkheads, ResilienceMetrics metrics, SheddingFilter shedding,
      @Value("${resilience.breaker.min-calls:20}") int minCalls,
      @Value("${resilience.breaker.failure-ratio:0.5}") double ratio,
      @Value("${resilience.breaker.open-ms:30000}") long openMs) {
    this.adapters = adapters;
    this.bulkheads = bulkheads;
    this.metrics = metrics;
    this.shedding = shedding;
    metrics.breaker("psp", minCalls, ratio, openMs, System::currentTimeMillis);
  }

  public record Knobs(double timeoutPct, double duplicatePct,
      double unknownStatePct, double error5xxPct) { }

  @PostMapping("/psp-profile")
  public Map<String, Object> setProfile(@RequestBody Knobs k) {
    int applied = 0;
    for (PaymentAdapter a : adapters.values()) {
      if (a instanceof TunablePsp m) {
        m.applyKnobs(k.timeoutPct(), k.duplicatePct(), k.unknownStatePct(), k.error5xxPct());
        applied++;
      }
    }
    return Map.of("applied_to", applied, "knobs", k);
  }

  @PostMapping("/psp-latency")
  public Map<String, Object> setLatency(@RequestBody Map<String, Long> body) {
    long min = body.getOrDefault("minMs", 2000L);
    long max = Math.max(min, body.getOrDefault("maxMs", 30000L));
    for (PaymentAdapter a : adapters.values()) {
      if (a instanceof com.openride.payment.adapter.SlowMockAdapter s) {
        s.applyLatency(min, max);
      }
    }
    return Map.of("latencyMinMs", min, "latencyMaxMs", max);
  }

  /** shared|split — runtime flip for before/after evidence pairs. */
  @PostMapping("/bulkhead-mode/{mode}")
  public Map<String, Object> setMode(@PathVariable String mode) {
    bulkheads.setMode(mode);
    return Map.of("mode", bulkheads.mode());
  }

  @GetMapping("/state")
  public Map<String, Object> state() {
    Map<String, Object> out = new java.util.HashMap<>(bulkheads.stats());
    out.put("inflight", shedding.inflightNow());
    out.put("breakers", metrics.breakerSnapshot());
    return out;
  }

  /** Submit blocking tasks to a named compartment — the analytics-consumer surrogate. */
  @PostMapping("/load/{pool}")
  public Map<String, Object> load(@PathVariable String pool,
      @RequestParam(defaultValue = "10") int tasks,
      @RequestParam(defaultValue = "2000") long ms) {
    ExecutorService target = switch (pool) {
      case "payments" -> bulkheads.pool(Bulkheads.PAYMENTS);
      case "dispatch" -> bulkheads.pool(Bulkheads.DISPATCH);
      default -> bulkheads.pool(Bulkheads.ANALYTICS);
    };
    int submitted = 0, rejected = 0;
    for (int i = 0; i < tasks; i++) {
      try {
        target.submit(() -> {
          try { Thread.sleep(ms); } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
        });
        submitted++;
      } catch (RejectedExecutionException full) {
        rejected++;
      }
    }
    return Map.of("pool", pool, "submitted", submitted, "rejected", rejected);
  }
}

