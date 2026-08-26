package com.openride.observability;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import java.util.Map;
import io.opentelemetry.context.propagation.TextMapGetter;
import io.opentelemetry.context.propagation.TextMapSetter;
import io.opentelemetry.exporter.otlp.trace.OtlpGrpcSpanExporter;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Guide 100 tracing wiring: OTel SDK with the error+slow+10% head sampler,
 * OTLP export to the ministack collector, and W3C header propagation helpers
 * for Kafka hops (contract §3).
 */
@Configuration
@ConditionalOnProperty(value = "tracing.enabled", havingValue = "true")
public class TracingConfig {

  public static final String TRACEPARENT_HEADER = "traceparent";

  static final TextMapSetter<Map<String, String>> HEADER_SETTER =
      (carrier, key, value) -> { if (carrier != null) carrier.put(key, value); };

  static final TextMapGetter<org.apache.kafka.common.header.Headers> KAFKA_GETTER =
      new TextMapGetter<>() {
        @Override public Iterable<String> keys(org.apache.kafka.common.header.Headers h) {
          var out = new java.util.ArrayList<String>();
          for (var x : h) out.add(x.key());
          return out;
        }
        @Override public String get(org.apache.kafka.common.header.Headers h, String key) {
          var v = h.lastHeader(key);
          return v == null ? null : new String(v.value(),
              java.nio.charset.StandardCharsets.UTF_8);
        }
      };

  @Bean
  public OpenTelemetry openTelemetry(
      @Value("${tracing.otlp-endpoint:http://127.0.0.1:4317}") String endpoint,
      @Value("${tracing.baseline-fraction:0.10}") double baselineFraction) {
    SdkTracerProvider provider = SdkTracerProvider.builder()
        .setSampler(new ErrorSlowSampler(baselineFraction))
        .addSpanProcessor(io.opentelemetry.sdk.trace.export.BatchSpanProcessor.builder(
            OtlpGrpcSpanExporter.builder()
                .setEndpoint(endpoint)
                .setTimeout(Duration.ofSeconds(5))
                .build())
            .setScheduleDelay(Duration.ofSeconds(2))
            .build())
        .build();
    io.opentelemetry.api.trace.Tracer t =
        provider.get("openride.app", "1.0.0");
    holdTracer(t);
    OpenTelemetrySdk sdk = OpenTelemetrySdk.builder()
        .setTracerProvider(provider)
        .setPropagators(io.opentelemetry.context.propagation.ContextPropagators
            .create(io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator
                .getInstance()))
        .build();
    OpenTelemetryHolder.set(sdk);
    return sdk;
  }

  /** Inject current context into Kafka headers (producer side). */
  /** Extract a consumer span parent from Kafka headers. */
  public Context extract(org.apache.kafka.common.header.Headers headers) {
    return OpenTelemetryHolder.get().getPropagators()
        .getTextMapPropagator().extract(Context.current(), headers, KAFKA_GETTER);
  }

  /** Static access for non-bean call sites (relay/consumers). */
  public static final class OpenTelemetryHolder {
    private static volatile OpenTelemetry instance = OpenTelemetry.noop();
    static void set(OpenTelemetry ot) { instance = ot; }
    public static OpenTelemetry get() { return instance; }
  }

  public static OpenTelemetry openTelemetry() { return OpenTelemetryHolder.get(); }

  private static volatile io.opentelemetry.api.trace.Tracer tracer = null;



  /** Noop until the bean wires the real one; safe for disabled-tracing runs. */
  public static io.opentelemetry.api.trace.Tracer appTracerStatic() {
    io.opentelemetry.api.trace.Tracer t = tracer;
    return t != null ? t : OpenTelemetry.noop().getTracer("openride.noop");
  }

  static void holdTracer(io.opentelemetry.api.trace.Tracer t) {
    if (t != null) tracer = t;
  }

  public static io.opentelemetry.api.trace.Tracer appTracer() {
    io.opentelemetry.api.trace.Tracer t = tracer;
    return t != null ? t : OpenTelemetry.noop().getTracer("openride.noop");
  }

  public void inject(java.util.Map<String, String> headersAlias) {
    // instance-level alias kept for publisher compatibility
    injectHeaders(headersAlias);
  }

  public static void injectHeaders(java.util.Map<String, String> headers) {
    OpenTelemetryHolder.get().getPropagators()
        .getTextMapPropagator().inject(Context.current(), headers, HEADER_SETTER);
  }
}
