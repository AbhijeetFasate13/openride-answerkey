# ADR-030 — Facts population: consumer-side fold (not MVs)

Decision: the analytics consumer folds each affected aggregate from
events_raw and inserts a complete snapshot row (ReplacingMergeTree ORDER BY
aggregate_id; reads FINAL).

Why not Materialized Views: MVs fire per-insert-block on raw events and can
only transform single rows — assembling a trips_fact snapshot needs a fold
across that trip's whole event history; an MV would double-count on
redelivery unless deduped upstream of the MV, and rebuilds require replaying
into the MV chain rather than plain SQL.

Property bought: idempotent rebuild is TRUNCATE + re-fold-all — same code
path as incremental folds, byte-identical state proven by drill.
