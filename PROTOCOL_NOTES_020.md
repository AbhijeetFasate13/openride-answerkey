# Validation Protocol Notes — Guide 020 (recorded BEFORE implementation)

Original: ORIGINAL_GUIDE_020.md · SHA256 aa199ce6…68ff5bd (pinned)

## Claims to build

Redis cache-aside on user/driver reads (TTL 300s/120s ±10% jitter, delete-on-write,
negative driver cache 60s), single-flight stampede defense, Redis-atomic token-bucket
rate limiter (capacity 50, refill 25/s, per API-key or IP) with contracted headers on
EVERY response and 429+Retry-After; cached reads p99 ≤10ms @500 RPS; hit ratio ≥90%
under skew; limiter overhead ≤3ms p99; two replicas share one budget.

## Prerequisites assumed

Guide 010 complete (modules, seeded DB, k6 present). Dev stack up.

## Environment this run

Unchanged from run 2 (JDK 25, Boot 3.5.4, k6 v2.2.0, compose project "compose").

## Objectively testable

1. Round-trip redis integration test
2. Second read within TTL → zero additional DB queries (counter-proven)
3. Negative cache: 100 bogus-driver GETs → exactly 1 DB load
4. Stampede: expired hot key + concurrent readers → exactly 1 load (deterministic unit
   for mechanism + IT for wiring)
5. Burst → ~50 allowed then 429s w/ correct headers; refill recovers; TWO instances
   share budget (drill script)
6. Cached p99 ≤10ms & hit-ratio ≥90% under skewed k6 mix (Micrometer counters)
7. Invalidation after write: evict hook removes keys; stale read impossible

## Ambiguities pre-registered (fix only when they bite)

- A-201: DB-query counting mechanism unspecified → primary `CountingJdbcTemplate`
  bean wrapping JdbcTemplate with AtomicLong counter (no extra deps).
- A-202: cache serialization unspecified → JSON via ObjectMapper + StringRedisTemplate.
- A-203: contract references mutation paths that don't exist in guide 010's API
  (only creates) → wire evict hooks at creation/recreate points; full PATCH-case lands
  when update endpoints exist. Documented limitation.
- A-204: two-replica proof → drill script boots jars on :8080/:8081 sharing Redis.
- A-205: hit-ratio observability → Micrometer counters cache.hit/miss +
  actuator metrics exposure.
- A-206: single-flight scope → per-JVM (matches Caffeine semantics; drill is
  single-instance). Distributed variant deferred.
- A-207: rate-limit coverage → all paths except /healthz,/readyz,/dev/**.
- A-208: Redis-down behavior unspecified → cache falls through to DB; limiter
  fails-open with WARN. Revisit in resilience stage.

## Forcing-problem answers (in writing, §1)

- Cache-aside+TTL still stampedes because expiry is a synchronized signal: every
  reader misses at the same instant and independently reloads — TTL bounds staleness,
  not concurrency. Single-flight collapses N misses into one load.
- Redis-only money/state dies with Redis flush/failover AND lacks durability/audit;
  Redis is a speed layer, Postgres is truth.
- Rate limiting must be shared: per-instance buckets multiply capacity by replica
  count — exactly the drift attackers probe for.

## Success criteria

All 7 claims executed with evidence; failures logged before fixes; clean-room pass;
ANNOTATED_GUIDE_020.md + report Run-3 + session log appended.
