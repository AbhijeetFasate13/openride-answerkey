# ANNOTATED GUIDE 090 — Analytics / ClickHouse (validation map)

Pin: ORIGINAL_GUIDE_090.sha256 = 290c1b75… · Notes A-891..898 · Run-11 CLEAN
Suite: 53u + 66IT BUILD SUCCESS · Evidence: target/evidence/g090/{freshness,forbidden_pg}.csv

| Contract | Implementation | Evidence |
|---|---|---|
| CH infra | compose clickhouse (env-cred user) + GenericContainer TC; deploy/clickhouse/init.sql | ITs bootstrap schema |
| payment.events | PaymentFsmService→OutboxWriter on every transition; relay topicFor() routing (fixed hardcoded trip.events) | pipeline e2e drill |
| Ingestion consumer | analytics group, PG-inbox gate + ReplacingMergeTree FINAL net | dup delivery ⇒ 0 rows |
| Facts | consumer-side folds (argMaxIf field-aware), rebuildFacts() | replay byte-identical |
| Panels 1-5 | AnalyticsPanelsController SQL + read_rows stats | truth checks green |
| Freshness SLO | server-side created_at↔inserted_at join | **p99=0.22s ≤60s** |
| Forbidden drill | PG GROUP BY scan ×8 under load | forbidden_pg.csv (dev scale) |
