# PROTOCOL NOTES — Guide 100 Observability & SLOs

Original pinned: sha256 43eee1f1e2915f34cee542f4d13a87…  (ORIGINAL_GUIDE_100.md)

## Pre-registered ambiguities

- **A-1001 tracing backend:** Jaeger all-in-one (OTLP grpc/4317 + UI 16686) in
  compose; app exports OTLP when `tracing.enabled=true` (opt-in like analytics).
- **A-1002 monolith process count:** guide-010 architecture is a modular
  monolith — the rider-journey trace crosses HTTP→Kafka→consumer spans in ONE
  JVM plus DB/Redis clients. "≥3 processes" is satisfied by service boundaries
  (http server span tree, broker hop with context-in-headers, consumer span
  tree, ledger/db children); deviation documented, not faked with extra pods.
- **A-1003 sampling:** head sampling via custom Sampler (keep ALL error spans,
  spans slower than 2 s, else 10 %). Tail-sampling processor lives in the
  collector config (deploy/otelcol/config.yaml: errors+slow+10 % baseline);
  the 100 %-error-retention gate is proven at the SDK layer by test.
- **A-1004 Kafka propagation:** W3C traceparent injected as a Kafka header on
  produce (EventPublisher), extracted on consume into a CONSUMER span linked to
  the producer trace (NotificationConsumer, AnalyticsConsumer).
- **A-1005 SLO math:** recording-rule equivalents unit-tested in SloBurnMathTest
  (burn = error_ratio / (1−target)); fast burn 14.4×/1 h, slow 6×/6 h,
  ticket 3×/24 h. Live Prometheus configs ship in deploy/prometheus/.
- **A-1006 alert drill:** 5xx storm simulated through the same math the rules
  use (counter series), CPU stress asserted NON-alerting by scanning
  alerts.yml for cause-based conditions (must be absent).
- **A-1007 dashboards:** RED/USE/business panels shipped as Grafana JSON under
  deploy/grafana/dashboards/; validation asserts metric names exist on
  /actuator/prometheus rather than screenshotting live Grafana.
