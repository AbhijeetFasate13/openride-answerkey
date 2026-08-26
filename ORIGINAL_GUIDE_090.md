# Guide 090 — Analytics (ClickHouse)

> **Status:** ready
> **Est. effort:** 12–15 hours
> **Prerequisites:** guide 060 (080 recommended)

---

## 1. Goal & the forcing problem

**Goal:** a real analytics pipeline — Kafka events → ClickHouse → dashboards — that
answers marketplace questions live, while the transactional system runs untouched.

**The forcing problem:** someone asks "what's the completion rate by vehicle type
this week?" You run it on Postgres. It scans 50M trip rows for 40 seconds, holds
buffers your hot path needs, and checkout latency doubles during the query. OLTP and
OLAP have opposite physical designs: row-oriented, transactional, current-state vs
column-oriented, immutable, append-heavy. Sharing one database means each workload's
worst case is the other's outage. The fix is architectural: events flow out (you
already have the outbox), an engine designed for aggregation stores them, and the
transactional database never sees an analytical query again.

**Before you build, answer in writing:**
- Why do columnar engines aggregate billions of rows fast? What do they trade away?
- Which of your event topics are facts, and what would dimensions be?
- What does "freshness" mean here, and what pipeline stage bounds it?

## 2. Research topics

Start from [`references/11-analytics-clickhouse.md`](../references/11-analytics-clickhouse.md):

- Columnar storage & compression — *why similar data adjacent compresses and scans fast*
- ClickHouse MergeTree family — *ORDER BY key design; why it IS the index*
- Materialized views — *pre-aggregation; what you can no longer answer after choosing one*
- Star schema basics — *facts vs dimensions in an event world*
- Lambda vs Kappa architecture — *where your single-pipeline design sits*
- Consumer-driven ingestion — *Kafka engine tables vs consumer-insert tradeoffs*

## 3. Contracts (fixed)

### Infrastructure

- ClickHouse in compose + Testcontainers (single node is fine; ADR notes the cliff)
- Ingestion consumer group `analytics` consumes `trip.events`, `driver.events`,
  `payment.events` (added to 080's outbox) → inserts raw events table

### Tables

```sql
events_raw (event_id String, event_type LowCardinality(String),
            aggregate_id String, occurred_at DateTime64(3),
            payload String)                              -- ORDER BY (event_type, occurred_at)

trips_fact (trip_id String, requested_at DateTime64(3), completed_at Nullable(DateTime64(3)),
            cancelled_at Nullable(DateTime64(3)), cancel_by LowCardinality(Nullable(String)),
            vehicle_type LowCardinality(String), pickup_cell UInt64,  -- h3 cell as uint
            dropoff_cell UInt64, fare_minor UInt64 DEFAULT 0,
            status LowCardinality(String))                -- populated by MV/consumer from events

payments_fact (payment_id String, trip_id String, captured_at Nullable(DateTime64(3)),
               amount_minor UInt64, fee_minor UInt64, status LowCardinality(String))
```

- H3 cells stored as `UInt64` (cell IDs) — resolution documented in ADR
- Freshness SLO: **event visible in facts p99 ≤ 60s** after commit

### Dashboards (Grafana over ClickHouse — build all five panels)

1. Rides/hour (completed) + cancellation rate overlay, by vehicle type
2. Supply/demand heatmap: available drivers per pickup-cell vs trips requested, hour×cell
3. Payment success rate + failure-reason breakdown, hourly
4. Driver utilization: % of online time on-trip, distribution
5. Matching funnel: requested → assigned → started → completed, with drop-off %

## 4. Build tasks

1. ClickHouse wired into compose + Testcontainers; smoke insert/select.
2. Raw-events consumer (inbox-idempotent — reuse 070 machinery).
   *Check:* duplicate delivery → zero duplicate rows.
3. Facts population (consumer-side upsert logic or MVs — your call, defend in ADR).
   *Check:* replaying a day of events produces identical fact state (idempotent rebuild).
4. Five dashboard panels with contracted queries; each panel's SQL reviewed for
   ORDER BY alignment (query must not scan what its key excludes — show query stats).
5. **Freshness test under load:** run 25%-load traffic while measuring commit→visible
   latency; publish histogram; prove p99 ≤ 60s.
6. **The forbidden-query drill:** run the equivalent analytical query against Postgres
   under load — record the damage (p99 impact on trip endpoints). This graph justifies
   the entire guide; put it in your PR.

**Out of scope:** multi-node ClickHouse, replication, retention tiers, BI tools beyond
Grafana.

## 5. Acceptance gates

- [ ] All five dashboards live and answering contracted questions correctly
      (verify numbers against DB truth via spot queries)
- [ ] Freshness p99 ≤ 60s under load (histogram published)
- [ ] Idempotent rebuild drill: event replay ⇒ byte-identical fact tables
- [ ] Forbidden-query drill: Postgres damage graph published
- [ ] Query efficiency: each panel shows parts scanned / rows read consistent with
      its ORDER BY key
- [ ] ADRs: *facts population approach (consumer vs MV)*, *ORDER BY key choices*,
      *H3 cell resolution for analytics*

## 6. AI guardrails

**Permitted:** "Why does this query scan all parts despite my ORDER BY?" · "Review my
MV for double-counting on redelivery."
**Banned:** "Design my schema" · "Write the ingestion consumer."

## 7. Exit checklist

- [ ] All gates checked
- [ ] ADRs filed
- [ ] Journal: which question can your dashboards NOT answer, and what would change that
- [ ] Compared with `main`
