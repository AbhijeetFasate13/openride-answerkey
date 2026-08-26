package com.openride.observability;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Headers;

/**
 * Consumer-side hop of the W3C propagation chain (guide 100 A-1004).
 * Static because call sites live in components that must work when tracing
 * is disabled (noop SDK returns invalid spans — zero overhead path).
 */
public final class KafkaTrace {

  public static final String TRACEPARENT_HEADER = "traceparent";

  private KafkaTrace() { }

  private static final io.opentelemetry.context.propagation.TextMapGetter<Headers>
      KAFKA_GETTER = new io.opentelemetry.context.propagation.TextMapGetter<>() {
        @Override public Iterable<String> keys(Headers h) {
          var out = new java.util.ArrayList<String>();
          for (var x : h) out.add(x.key());
          return out;
        }
        @Override public String get(Headers h, String key) {
          var v = h.lastHeader(key);
          return v == null ? null : new String(v.value(),
              java.nio.charset.StandardCharsets.UTF_8);
        }
      };

  /** Extract parent context from record headers (invalid when disabled). */
  public static Context extract(Headers headers) {
    return TracingConfig.openTelemetry().getPropagators()
        .getTextMapPropagator().extract(Context.current(), headers, KAFKA_GETTER);
  }

  public static Span startConsume(Context parent, ConsumerRecord<String, String> r) {
    return TracingConfig.appTracer().spanBuilder("kafka.consume " + r.topic())
        .setSpanKind(SpanKind.CONSUMER)
        .setParent(parent)
        .setAttribute("messaging.kafka.topic", r.topic())
        .setAttribute("messaging.kafka.partition", (long) r.partition())
        .startSpan();
  }

  public static Scope makeCurrent(Span s) { return s.makeCurrent(); }

  public static void end(Span s, Throwable err) {
    if (s == null) return;
    if (err != null) {
      s.recordException(err);
      s.setStatus(io.opentelemetry.api.trace.StatusCode.ERROR, err.toString());
    }
    s.end();
  }
}
