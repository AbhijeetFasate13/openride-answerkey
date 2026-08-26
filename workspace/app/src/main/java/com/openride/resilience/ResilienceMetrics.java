package com.openride.resilience;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * Breaker states/transitions + retry + shedding counters. Gauges bind to
 * STRONGLY referenced objects (F-070-06 lesson) held in these maps.
 */
@Component
public class ResilienceMetrics implements CircuitBreaker.Listener {

  private final MeterRegistry registry;
  private final int defaultMinCalls;
  private final double defaultFailureRatio;
  private final long defaultOpenMillis;
  final Map<String, CircuitBreaker> breakers = new ConcurrentHashMap<>();   // strong refs
  final Map<String, Integer> stateView = new ConcurrentHashMap<>();
  final Map<String, Counter> transitions = new ConcurrentHashMap<>();
  final Map<String, Counter> outcomes = new ConcurrentHashMap<>();

  public ResilienceMetrics(MeterRegistry registry,
      @Value("${resilience.breaker.min-calls:20}") int defaultMinCalls,
      @Value("${resilience.breaker.failure-ratio:0.5}") double defaultFailureRatio,
      @Value("${resilience.breaker.open-ms:30000}") long defaultOpenMillis) {
    this.registry = registry;
    this.defaultMinCalls = defaultMinCalls;
    this.defaultFailureRatio = defaultFailureRatio;
    this.defaultOpenMillis = defaultOpenMillis;
    Gauge.builder("resilience_breaker_state", stateView,
            m -> m.values().stream().mapToInt(Integer::intValue).max().orElse(0))
        .tag("note", "see-tagged-breaker-gauges")
        .register(registry);
  }

  /** Configured-default breaker for a dependency (memoized by name). */
  public CircuitBreaker breaker(String dependency) {
    return breaker(dependency, defaultMinCalls, defaultFailureRatio,
        defaultOpenMillis, System::currentTimeMillis);
  }

  public CircuitBreaker breaker(String dependency, int minCalls, double ratio,
      long openMillis, CircuitBreaker.LongSupplier clock) {
    CircuitBreaker cb = new CircuitBreaker(dependency, minCalls, ratio, openMillis,
        clock, this);
    CircuitBreaker prev = breakers.putIfAbsent(dependency, cb);
    if (prev != null) return prev;
    stateView.put(dependency, 0);
    Gauge.builder("resilience_breaker_state_" + dependency, cb,
            c -> (double) c.state().ordinal())
        .description("0=CLOSED 1=OPEN 2=HALF_OPEN")
        .register(registry);
    return cb;
  }

  @Override public void onTransition(String dep, CircuitBreaker.State from,
      CircuitBreaker.State to) {
    stateView.put(dep, to.ordinal());
    transitions.computeIfAbsent(dep + "|" + from + "->" + to,
        k -> Counter.builder("resilience_breaker_transitions")
            .tags("dependency", dep, "from", from.name(), "to", to.name())
            .register(registry)).increment();
  }

  @Override public void onOutcomeRecorded(String dep, boolean success) {
    outcomes.computeIfAbsent(dep + "|" + success,
        k -> Counter.builder("resilience_breaker_outcomes")
            .tags("dependency", dep, "success", String.valueOf(success))
            .register(registry)).increment();
  }

  public List<Map<String, Object>> breakerSnapshot() {
    List<Map<String, Object>> out = new ArrayList<>();
    breakers.forEach((dep, cb) -> out.add(Map.of(
        "dependency", dep, "state", cb.state().name())));
    return out;
  }
}
