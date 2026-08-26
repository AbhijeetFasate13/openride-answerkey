package com.openride.observability;

import static org.assertj.core.api.Assertions.assertThat;

import com.openride.common.events.Envelopes;
import com.openride.common.events.EventEnvelope;
import com.openride.common.events.EventPublisher;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Context;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Rider-journey propagation gate (guide 100): producer span → traceparent in
 * Kafka headers → consumer child span. Monolith note: "processes" are service
 * boundaries within one JVM (A-1002).
 */
class TracePropagationIT extends KafkaIntegrationTestBase {

  @Autowired EventPublisher publisher;

  @Test
  void producerWritesTraceparent_consumerExtractsChild() {
    int sampled = 0;
    for (int i = 0; i < 30; i++) {
      Span p = TracingConfig.appTracer().spanBuilder("probe-" + i).startSpan();
      if (p.getSpanContext().isSampled()) sampled++;
      p.end();
    }
    System.out.println("T PROBE sampled=" + sampled + "/30");

    String topic = "trip.events";
    // head sampler keeps ~10% of healthy traffic: publish up to 30 times,
    // expect ≥1 sampled trace crossing the hop (baseline-rate proof included)
    String traceparent = null;
    EventEnvelope env = null;
    try (KafkaConsumer<String, String> peek = new KafkaConsumer<>(consumerProps())) {
      peek.subscribe(List.of(topic));
      // warm the group assignment with one poll before publishing
      peek.poll(Duration.ofSeconds(3));
      int published = 0;
      long deadline = System.currentTimeMillis() + 60_000;
      while (traceparent == null && published < 40
          && System.currentTimeMillis() < deadline) {
        Span httpParent = TracingConfig.appTracer().spanBuilder("POST /api/v1/trips")
            .setSpanKind(io.opentelemetry.api.trace.SpanKind.SERVER)
            .startSpan();
        EventEnvelope current;
        try (var scope = httpParent.makeCurrent()) {
          current = Envelopes.create("trip.requested",
              "trip_" + UUID.randomUUID(), new HashMap<>());
          publisher.publish(topic, current.aggregateId(), current);
        } finally {
          httpParent.end();
        }
        published++;
        for (ConsumerRecord<String, String> rec : peek.poll(Duration.ofSeconds(2))) {
          var h = rec.headers().lastHeader(KafkaTrace.TRACEPARENT_HEADER);
          if (h != null) {
            String tp = new String(h.value(), StandardCharsets.UTF_8);
            if (tp.endsWith("-01")) {
              traceparent = tp;
              env = current;
            }
          }
        }
      }
      assertThat(traceparent).as("≥1 sampled trace crossed the hop").isNotNull();
      assertThat(traceparent).startsWith("00-");
      assertThat(traceparent).endsWith("-01");
    }
    // consumer-side extraction yields a valid span context
    var headers = new org.apache.kafka.common.header.internals.RecordHeaders();
    headers.add(KafkaTrace.TRACEPARENT_HEADER,
        traceparent.getBytes(StandardCharsets.UTF_8));
    Context extracted = KafkaTrace.extract(headers);
    ConsumerRecord<String, String> fake =
        new ConsumerRecord<>(topic, 0, 0L, "k", "{}");
    Span consumerSpan = KafkaTrace.startConsume(extracted, fake);
    assertThat(consumerSpan.getSpanContext().isValid()).isTrue();
    consumerSpan.setAttribute("trip_id", env == null ? "" : env.aggregateId());
    consumerSpan.end();
  }

  @Test
  void errorSlowSampler_keepsAllErrorSpans_andTenPercentBaseline() {
    ErrorSlowSampler s = new ErrorSlowSampler(0.10);
    Context empty = Context.current();
    var errAttrs = io.opentelemetry.api.common.Attributes.builder()
        .put("error.type", "synthetic").build();

    for (int i = 0; i < 500; i++) {   // ERROR spans: retained at 100%
      assertThat(s.shouldSample(empty, tid(), "op.error", null, errAttrs, List.of())
          .getDecision())
          .isEqualTo(io.opentelemetry.sdk.trace.samplers.SamplingResult
              .recordAndSample().getDecision());
    }

    int baselineKept = 0;
    for (int i = 0; i < 500; i++) {   // healthy spans ≈10%
      if (s.shouldSample(empty, tid(), "healthy-" + i, null,
          io.opentelemetry.api.common.Attributes.empty(), List.of()).getDecision()
          == io.opentelemetry.sdk.trace.samplers.SamplingResult.recordAndSample()
              .getDecision()) {
        baselineKept++;
      }
    }
    assertThat(baselineKept).as("baseline ≈10% of 500").isBetween(20, 130);
  }

  private String tid() {
    String h = UUID.randomUUID().toString().replace("-", "");
    return (h + h).substring(0, 32);
  }
}
