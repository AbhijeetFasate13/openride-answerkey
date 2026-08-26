package com.openride.observability;

import java.util.List;

/**
 * SLO burn-rate math mirroring the Prometheus recording rules in
 * deploy/prometheus/alerts.yml (single source of truth for thresholds).
 * Fast burn pages at 14.4× over 1h; slow burn at 6× over 6h; ticket at 3×/24h.
 */
public final class SloBurnMath {

  public record Window(double errorRatio, long minutes) { }

  public static double budgetConsumption(double errorRatio, double sloTarget) {
    if (errorRatio <= sloTarget) return 0;             // healthy: within budget
    // consumed fraction of the error budget this window
    return errorRatio / (1 - sloTarget);
  }

  /** burn multiple = observed bad-rate ÷ allowed bad-rate. */
  public static double burnMultiple(double errorRatio, double sloTarget) {
    double budget = 1 - sloTarget;
    return budget <= 0 ? Double.MAX_VALUE : errorRatio / budget;
  }

  public static boolean fastBurn(List<Window> oneHourWindows, double sloTarget) {
    return weightedBurn(oneHourWindows, sloTarget) >= 14.4;
  }

  public static boolean slowBurn(List<Window> sixHourWindows, double sloTarget) {
    return weightedBurn(sixHourWindows, sloTarget) >= 6.0;
  }

  public static boolean ticket(List<Window> twentyFourHourWindows, double sloTarget) {
    return weightedBurn(twentyFourHourWindows, sloTarget) >= 3.0;
  }

  /** request-weighted burn across the window's sub-slices. */
  public static double weightedBurn(List<Window> slices, double sloTarget) {
    long total = slices.stream().mapToLong(w -> 1).sum();
    if (total == 0) return 0;
    return slices.stream()
        .mapToDouble(w -> burnMultiple(w.errorRatio(), sloTarget))
        .average().orElse(0);
  }

  private SloBurnMath() { }
}
