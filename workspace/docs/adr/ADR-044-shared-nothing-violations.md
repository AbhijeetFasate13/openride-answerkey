# ADR-044 — Scale-out decisions & shared-nothing violations

Shared-nothing audit: Postgres/Kafka/ClickHouse are per-instance processes
(nothing shared across app instances ✓). VIOLATIONS found: single Redis for
hot state + rate limiting (shared; partition by cell hash when needed),
single ingest-writer thread (serialize point — scale = shard by driver id),
Hikari pool per JVM (fine), outbox relay competes on one table but SKIP
LOCKED makes multi-instance safe ✓. Decisions: consumer lag KEDA scaling for
writers; Redis Cluster only if hot-key metrics demand it.
