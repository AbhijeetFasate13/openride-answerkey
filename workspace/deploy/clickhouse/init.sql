-- Guide 090 analytics schema (ADR-030/031/032)
CREATE DATABASE IF NOT EXISTS analytics;

CREATE TABLE IF NOT EXISTS analytics.events_raw (
  event_id     String,
  event_type   LowCardinality(String),
  aggregate_id String,
  occurred_at  DateTime64(3),
  inserted_at  DateTime64(3) DEFAULT now64(3),
  payload      String
) ENGINE = ReplacingMergeTree
ORDER BY (event_type, occurred_at, event_id);

CREATE TABLE IF NOT EXISTS analytics.trips_fact (
  trip_id      String,
  requested_at DateTime64(3),
  completed_at Nullable(DateTime64(3)),
  cancelled_at Nullable(DateTime64(3)),
  cancel_by    LowCardinality(Nullable(String)),
  vehicle_type LowCardinality(String),
  pickup_cell  UInt64,
  dropoff_cell UInt64,
  fare_minor   UInt64 DEFAULT 0,
  status       LowCardinality(String)
) ENGINE = ReplacingMergeTree ORDER BY trip_id;

CREATE TABLE IF NOT EXISTS analytics.payments_fact (
  payment_id  String,
  trip_id     String,
  captured_at Nullable(DateTime64(3)),
  amount_minor UInt64,
  fee_minor   UInt64,
  status      LowCardinality(String)
) ENGINE = ReplacingMergeTree ORDER BY payment_id;
