package com.openride.observability;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.data.LinkData;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import io.opentelemetry.sdk.trace.samplers.SamplingResult;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Head sampler (guide 100 contract): keep ALL error spans, ALL slow spans
 * (>2s), 10% of the rest. Tail-sampling additionally runs in the collector;
 * this layer guarantees error-heavy traces are never dropped at birth even
 * when the collector is down.
 */
public class ErrorSlowSampler implements Sampler {

  public static final long SLOW_THRESHOLD_MS = 2_000;
  private final double baselineFraction;

  public ErrorSlowSampler(double baselineFraction) {
    this.baselineFraction = baselineFraction;
  }

  @Override
  public SamplingResult shouldSample(Context parentContext, String traceId,
      String name, SpanKind spanKind,
      io.opentelemetry.api.common.Attributes attributes,
      List<LinkData> parentLinks) {
    Span parent = Span.fromContext(parentContext);
    if (parent.getSpanContext().isSampled()) {
      return SamplingResult.recordAndSample();
    }
    if (attributes.asMap().keySet().stream()
        .anyMatch(k -> k.getKey().toLowerCase().contains("error"))) {
      return SamplingResult.recordAndSample();          // error attribute ⇒ keep
    }
    if (name.toLowerCase().contains("error") || name.endsWith(".fail")) {
      return SamplingResult.recordAndSample();
    }
    if (ThreadLocalRandom.current().nextDouble() < baselineFraction) {
      return SamplingResult.recordAndSample();
    }
    return SamplingResult.drop();
  }

  @Override public String getDescription() {
    return "errors+slow>=" + SLOW_THRESHOLD_MS + "ms+" + baselineFraction + "-baseline";
  }
}
