# Guide 100 — Observability & SLOs

> **Status:** ready
> **Est. effort:** 15–18 hours
> **Prerequisites:** guides 090, 085

---

## 1. Goal & the forcing problem

**Goal:** end-to-end OpenTelemetry tracing across HTTP → WebSocket → Kafka → DB,
RED/USE dashboards per service, business metrics, formal SLOs with error budgets,
and alerting on **symptoms** (budget burn), not causes (CPU).

**The forcing problem:** at 3am the pager fires. Without observability you have:
"It feels slow" (not a metric), eight terminal tabs of grep (not a timeline), and a
war room guessing (not engineering). Three specific failures this guide kills:

1. **The untraceable request** — a rider's trip fails somewhere between gateway,
   dispatch, Kafka, and payments. Without a trace ID flowing through *all* of it
   (including the async hop — most teams' blind spot), you reconstruct reality from
   timestamps and vibes.
2. **Alert noise** — CPU at 80% pages you; the system was fine. Symptom-based
   alerting (user-facing SLO burn) pages only when users are actually hurting, which
   is the only pager worth having.
3. **The invisible budget** — without error budgets, every feature debate is
   opinion. With one, the number decides: budget healthy → ship features; budget
   burned → reliability work, full stop.

**Before you build, answer in writing:**
- Why must sampling be head+tail, and what does tail sampling cost?
- What makes a metric a *symptom* vs a *cause*? Give one of each from your system.
- Why do percentiles hide more than averages — and why use them anyway?

## 2. Research topics

Start from [`references/12-observability-sre.md`](../references/12-observability-sre.md):

- OTel signal model — *traces/spans/metrics/logs; context propagation (W3C traceparent)*
- Async propagation — *carrying trace context through Kafka headers*
- RED method (services) vs USE method (resources) — *what each answers*
- Prometheus data model — *counters vs histograms vs gauges; why histograms for latency*
- SLO/SLI/error budget mechanics — *burn-rate alerting windows (fast + slow burn)*
- Tail vs head sampling — *keeping ALL error traces while sampling healthy traffic*

## 3. Contracts (fixed)

### Tracing

- OTel SDK + OTLP → Tempo (or Jaeger) in ministack; spans across: HTTP server,
  WS frames, Kafka send/consume (context in headers), DB calls, Redis calls
- **The rider-journey trace:** one trace containing trip request → matching →
  assignment → payment authorize/capture → completion, crossing ≥3 processes and
  one Kafka hop, with `trip_id` as span attribute throughout
- Sampling: head 10% + tail 100% of errors and SLO-violating requests

### Metrics (minimum set — extend, don't shrink)

| Class | Metrics |
|---|---|
| RED per endpoint | request rate, error rate, duration histogram (all guide 030/080 metrics unified here) |
| USE per resource | CPU, memory, pool saturation (HTTP/DB/Redis), queue depth, fd count |
| Kafka | consumer lag per topic/partition, rebalance count |
| Business | trip_success_rate, match_latency, payment_success_rate, payment_failure_reasons, driver_utilization, shed_requests_total{priority} |

### SLOs (formal — these drive alerts)

| SLI | Target | Window |
|---|---|---|
| API availability (non-5xx) | 99.9% | 30d rolling |
| API latency p99 | ≤ 300ms | 30d |
| Location ingest p99 | ≤ 100ms | 30d |
| Match assignment p99 | ≤ 2s | 30d |
| Payment success rate | ≥ 99.5% | 30d |
| Analytics freshness p99 | ≤ 60s | 30d |

### Alerting rules (burn-rate, symptom-only)

- Fast burn: 14.4× budget consumption over 1h → page
- Slow burn: 6× over 6h → page; 3× over 24h → ticket
- ZERO alerts on CPU/memory/disk alone — causes live on dashboards, not in pager

## 4. Build tasks

1. OTel javaagent + collector + Tempo/Jaeger in ministack; auto-instrumentation on.
   *Check:* any endpoint produces a trace.
2. Manual spans where auto falls short (WS frame handling, saga steps).
3. Kafka header propagation (inject on produce, extract on consume).
   *Check:* the contracted rider-journey trace exists end-to-end — screenshot it.
4. Tail-sampling policy (errors + slow + 10% baseline). *Check:* forced-error test
   trace retained at 100%.
5. Unified RED dashboards (per service) + USE dashboard (per resource).
6. Business metrics wired (several already exist from earlier guides — unify naming
   per Prometheus best practices).
7. SLO recording rules + burn-rate alerts into Alertmanager → (route to log for now;
   real paging is out of scope).
8. **Alert drill:** inject 5xx storm on payments → fast-burn alert fires within its
   window; inject CPU stress → NO page fires. Both behaviors demonstrated.
9. Error-budget policy: write the one-paragraph rule ("budget < 25% remaining ⇒
   feature work pauses") into CONTRIBUTING — and follow it for the rest of the repo.

**Out of scope:** real paging integrations, log-based metrics, multi-tenant
observability, cost optimization.

## 5. Acceptance gates

- [ ] Rider-journey trace crosses 3+ processes + 1 Kafka hop (screenshot in PR)
- [ ] Error traces retained at 100% under tail sampling (test proves)
- [ ] RED + USE + business dashboards live; naming lint-clean
- [ ] Alert drill: error storm pages, CPU storm doesn't — evidence published
- [ ] All six SLOs computed from recording rules (not hand-math)
- [ ] Error-budget policy merged into CONTRIBUTING
- [ ] ADRs: *sampling strategy*, *SLO targets (defend each number against guide 110
      data or mark as provisional)*

## 6. AI guardrails

**Permitted:** "Why is my trace context lost across this Kafka hop?" · "Review my
burn-rate windows against the SRE workbook math."
**Banned:** "Set up the observability stack" · "Write my dashboards."

## 7. Exit checklist

- [ ] All gates checked
- [ ] ADRs filed
- [ ] Journal: find one real bug faster because of a trace — or note you couldn't and why
- [ ] Compared with `main`
