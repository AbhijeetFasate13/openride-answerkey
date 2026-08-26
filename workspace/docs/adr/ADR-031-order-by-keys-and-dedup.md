# ADR-031 — ORDER BY keys (the index) + ReplacingMergeTree dedup

events_raw ORDER BY (event_type, occurred_at, event_id): contracted prefix
(event_type, occurred_at) first so every panel's type/time filter prunes
parts; event_id appended so ReplacingMergeTree has a per-event dedup key —
the contract's two-column key alone would collapse DISTINCT events sharing
type+timestamp. Facts ORDER BY their entity id; all fact reads use FINAL.

Tradeoff accepted: FINAL forces merge-on-read cost at query time; at dev
scale this is negligible and correctness beats pre-merged speed.
