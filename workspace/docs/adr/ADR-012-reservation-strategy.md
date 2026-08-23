# ADR-012 — Reservation strategy choice (S1–S4 benchmarked)

Date: 2026-08-23 · Status: accepted · Run: guide 040 validation

## Context

The contract requires implementing ALL four reservation strategies behind one
interface, proving T-1 for each under a 100-rider contention harness (20 runs),
and choosing one citing OUR benchmark numbers — including an argument for why
NOT distributed locks.

## Our numbers (docs/matching/benchmark.md, median of 5 rounds)

100 virtual-thread riders; contention C× = riders-per-driver ratio:

| Strategy | 1× | 10× | 100× | p99 @100× |
|---|---|---|---|---|
| S1 DB atomic CAS | 10.8k/s | 21.6k/s | 16.3k/s | 5.3 ms |
| S2 optimistic version | 7.4k/s | 4.0k/s | 3.4k/s | 29.4 ms |
| S3 Redis lease + DB confirm | 8.1k/s | 38.7k/s | 54.1k/s | 1.3 ms |
| S4 pessimistic FOR UPDATE | 4.9k/s | 5.9k/s | 2.8k/s | 35.9 ms |

Winners column sanity-checked every round (= min(riders, drivers)) after
F-040-07 taught us benchmarks can publish confident nonsense without outcome
invariants. T-1 harness: zero double-assignments across 20 runs × 4 strategies;
loser rejection < 100 ms once connection-pool queueing was eliminated
(F-040-05).

## Decision

**S1 (DB atomic CAS) as the default** (`matching.strategy=S1`), with S3 kept
one config flip away for scale-out.

## Rationale

- S1 needs no second source of truth and its WHERE-clause IS the invariant:
  auditable in one line of SQL. ≥16k reserves/s at 100× contention is ~3 orders
  of magnitude above any dispatch rate this system will see at contracted scale.
- S3 is the throughput king at high contention because the lease absorbs losers
  before Postgres is touched — but it buys that with divergence risk (our drill
  b documents exactly what leaks and what repairs it), TTL management, and the
  fence/consistency debates the guide's don't-peek boundary points toward.
- **Why NOT distributed locks here:** Redlock-style multi-node locks solve a
  problem we don't have — our truth lives in ONE Postgres primary; there is no
  lock manager to distribute. A single-row CAS gives strictly stronger
  guarantees (the lock state IS the committed row) with less machinery. The
  Redis LEASE variant earns its keep only as a load-shedding pre-filter, not as
  truth.
- The slowest strategy can still be right (journal answer): S4's single
  well-understood transactional path is the easiest to audit and hardest to
  misuse; at real dispatch volumes (~tens/s) its ceiling never matters.
- S2's bounded-retry churn makes it worst-in-class under contention here — it
  pays read+failed-write per attempt precisely when contention is highest.

## Consequences / successor concerns

- Hot state must reflect reservation transitions or candidates lie (F-040-10):
  reserve → avail=0, release → avail=1. This coupling is the price of cheap
  candidate reads.
- Guide 050's FSM inherits `drivers.reserved_trip_id` and ON_TRIP transition
  via `confirmAssignment`.
- Startup reconciliation for JVM-death-orphaned RESERVED rows remains open
  (documented in drills output); revisit with guide 070's outbox patterns.
