# PROTOCOL NOTES — Guide 090 Analytics (ClickHouse)

Original pinned: sha256 290c1b7581b5c0e18cf9151c289833…  (ORIGINAL_GUIDE_090.md, 116 lines)

## Pre-registered ambiguities

- **A-891 engine choice:** events_raw = ReplacingMergeTree ORDER BY
  (event_type, occurred_at, event_id) — the contracted two-key prefix is
  preserved as leading ORDER BY columns (panel pruning intact); event_id
  appended so ReplacingMergeTree dedup key is per-event (contract's 2-key
  version cannot dedup distinct events sharing type+timestamp). Deviation
  documented in ADR-031.
- **A-892 facts population = CONSUMER-SIDE FOLD** (ADR-030): on each relevant
  event the consumer re-folds THAT aggregate from events_raw and inserts a
  full snapshot row into trips_fact/payments_fact (ReplacingMergeTree ORDER
  BY aggregate_id; reads use FINAL). Chosen over MVs: folds are plain SQL,
  replay-safe by construction, no join-diamond double-count on redelivery.
- **A-893 idempotency layering:** PG inbox processed_events(consumer='analytics')
  gates each Kafka batch (070 machinery, exactly-once effect at the door);
  CH ReplacingMergeTree + FINAL reads are the safety net for crash-between-
  pg-commit-and-ch-insert windows. Idempotent-rebuild drill truncates facts
  and re-folds ALL of events_raw → must equal pre-truncate FINAL state.
- **A-894 H3 resolution:** res 9 (~174 m edge) for pickup/dropoff cells —
  fine enough for supply/demand heatmap at city scale, uint64 via
  H3.h3ToString→parse to UInt64? NO: store h3ToLong? h3-java v4 uses long
  natively → UInt64 via BitFormat: cell long cast to UInt64 (documented).
- **A-895 freshness measurement:** consumer records insert-time; latency
  sample = ch_insert_time − outbox_published_at (per event payload echo);
  harness polls CH for recent batches under 25 % load; p99 ≤ 60 s asserted.
- **A-896 forbidden-query drill scale:** dev dataset is ~10 k trips, not 50 M;
  drill runs a full-scan GROUP BY repeatedly against Postgres under load and
  publishes endpoint p99 damage vs baseline at honest stated scale.
- **A-897 dashboards:** Grafana itself stays compose-infra; validation proves
  the five PANEL QUERIES via /api/v1/analytics/panels/{1..5} returning rows +
  read_rows/parts stats (system.query_log after FLUSH LOGS), numbers verified
  against DB truth.
- **A-898 payment.events:** PaymentFsmService transitions append OutboxWriter
  envelopes (payment.created/authorized/captured/refund_pending/refunded/
  failed); relay routes by event_type prefix (trip.*→trip.events,
  driver.*→driver.events, payment.*→payment.events).
