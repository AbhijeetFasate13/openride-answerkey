# Guide 010 — Modular Monolith Foundations

> **Status:** ready
> **Est. effort:** 20–25 hours
> **Prerequisites:** guide 000

---

## 1. Goal & the forcing problem

**Goal:** the marketplace's core domain — users, drivers, vehicles, trip requests —
as a *modular* monolith on PostgreSQL: versioned migrations, deliberate indexing,
transactional writes, cursor pagination, and package boundaries strict enough that
later service extraction is a move, not a rewrite.

**The forcing problem:** three failures this stage pre-empts, all invisible at
development scale and fatal at production scale:

1. **Missing/wrong indexes** — a query that takes 4ms on 1k rows takes 4 seconds on
   10M. Nothing in your test suite turns red; your p99 just quietly dies.
2. **N+1 access patterns** — one API call becomes 500 queries. Latency looks fine
   locally (loopback RTT ≈ 0) and collapses over a real network.
3. **Offset pagination** — `LIMIT 20 OFFSET 100000` forces the database to walk and
   discard 100k rows. Cost grows linearly with page depth.

And one structural failure: a "modular monolith" with no enforced module boundaries
is a ball of mud with extra steps — extraction in guide 060 becomes impossible.

**Before you build, answer in writing:**
- What does `EXPLAIN ANALYZE` tell you that wall-clock timing cannot?
- Why does `OFFSET` get slower with depth while keyset pagination doesn't?
- What breaks if the trip module queries the driver module's tables directly?

## 2. Research topics

Start from [`references/03-postgresql.md`](../references/03-postgresql.md) and
[`references/02-spring-boot.md`](../references/02-spring-boot.md):

- Relational schema design & normalization — *when is denormalizing a deliberate win?*
- Composite indexes & the leftmost-prefix rule — *why does column order matter?*
- `EXPLAIN ANALYZE` — *estimated rows vs actual rows; when do they diverge and why?*
- MVCC & isolation levels — *which anomaly does READ COMMITTED permit that
  REPEATABLE READ prevents?*
- Connection pooling — *why must pool size ≪ thread count? What's the math?*
- Flyway — *why are migrations code, and what makes one irreversible?*
- Cursor (keyset) pagination — *what makes a stable sort key?*
- ArchUnit — *how do you make architectural rules executable?*

## 3. Contracts (fixed)

### REST API (all JSON; errors are RFC 7807 `application/problem+json`)

```
POST   /api/v1/users                     → 201 User | 409 email/phone taken
GET    /api/v1/users/{id}                → 200 User | 404
POST   /api/v1/drivers                   → 201 Driver
POST   /api/v1/drivers/{id}/vehicles     → 201 Vehicle | 409 plate taken
GET    /api/v1/drivers/{id}              → 200 {driver, vehicles[]}
POST   /api/v1/trip-requests             → 201 TripRequest | 422 validation
GET    /api/v1/trip-requests/{id}        → 200 | 404
GET    /api/v1/trip-requests?rider_id=&status=&limit≤100&cursor=  → {items[], next_cursor|null}
PATCH  /api/v1/trip-requests/{id}/cancel → 200 {status:"CANCELLED"} | 409 if not REQUESTED
```

### Schema (V1 migration must produce exactly this shape)

```sql
users         (id uuid PK, email CITEXT UNIQUE NOT NULL, phone VARCHAR(20) UNIQUE NOT NULL,
               name VARCHAR(120) NOT NULL, created_at TIMESTAMPTZ DEFAULT now())
drivers       (id uuid PK REFERENCES users(id), license_number VARCHAR(32) UNIQUE NOT NULL,
               rating NUMERIC(3,2) NOT NULL DEFAULT 5.00,
               status VARCHAR(16) NOT NULL DEFAULT 'OFFLINE'
                 CHECK (status IN ('OFFLINE','AVAILABLE','ON_TRIP')), created_at)
vehicles      (id uuid PK, driver_id UUID NOT NULL REFERENCES drivers(id),
               make VARCHAR(40), model VARCHAR(40), plate VARCHAR(16) UNIQUE NOT NULL,
               type VARCHAR(16) CHECK (type IN ('BIKE','AUTO','CAR')), created_at)
trip_requests (id uuid PK, rider_id UUID NOT NULL REFERENCES users(id),
               pickup_lat NUMERIC(9,6) NOT NULL, pickup_lng NUMERIC(9,6) NOT NULL,
               dropoff_lat NUMERIC(9,6) NOT NULL, dropoff_lng NUMERIC(9,6) NOT NULL,
               status VARCHAR(16) NOT NULL DEFAULT 'REQUESTED'
                 CHECK (status IN ('REQUESTED','CANCELLED','EXPIRED')),
               requested_at TIMESTAMPTZ DEFAULT now(), cancelled_at TIMESTAMPTZ)
```

Required indexes (justify each in your ADR):
- `trip_requests (rider_id, requested_at DESC)`
- `trip_requests (requested_at DESC) WHERE status = 'REQUESTED'` — *partial*

**Money rule (forward-looking):** any future amount column is `BIGINT` minor units
(paise). Never floats. Never `NUMERIC` for money arithmetic in application code.

### Module boundaries (package law, enforced by test)

```
com.openride.user/    api · domain · infra
com.openride.driver/  api · domain · infra
com.openride.trip/    api · domain · infra
com.openride.common/  problems · pagination · config
```

Cross-module calls go **only** through the other module's public service interface
(e.g. `trip` calls `DriverQueries.findById`). Reaching into another module's
repository or entities is a build-breaking violation.

### Non-functional

- 500 RPS mixed workload (80% read / 20% write): reads p99 ≤ 50ms, writes p99 ≤ 120ms
- All list endpoints cursor-paginated, hard cap `limit=100`
- Pool size: chosen, documented, and defended in an ADR (hint: the answer is not 100)

## 4. Build tasks

1. Root `pom.xml` + `app` module; Flyway wired to Testcontainers PostgreSQL.
   *Check:* `mvn verify` boots context and runs V1 migration.
2. `user` module end-to-end. *Check:* integration tests — create, get, duplicate → 409.
3. `driver` + `vehicle`. *Check:* nested vehicles in GET; duplicate plate → 409.
4. `trip` module incl. cancel guard. *Check:* cancelling a non-REQUESTED trip → 409;
   concurrent double-cancel → exactly one 200 (write the test that proves it).
5. Cursor pagination utility; wire into trip list. *Check:* page through 1,000 seeded
   rows — zero duplicates, zero gaps; record timing at page 1 vs page 1000.
6. Seeder (`make seed`): 10k users, 2k drivers, 3k vehicles, 50k trip_requests.
7. Baseline load run (k6 or equivalent) at contracted mix; publish the table.
8. **Index lab:** capture `EXPLAIN (ANALYZE, BUFFERS)` for the trip-list query with
   and without each index. Save both plans.
9. **Failure drill:** stop Postgres mid-write-burst → clients receive 5xx, zero
   partial rows exist afterward, recovery requires no manual repair.

**Don't-peek boundaries:** complete tasks 1–4 before researching pagination (task 5);
complete task 5 before looking at any caching material (that's guide 020).

**Out of scope:** authentication, geospatial logic, caching, events/Kafka, payments,
driver location. Stub them, don't build them.

## 5. Acceptance gates

- [ ] `mvn verify` green — unit + Testcontainers integration suite
- [ ] **ArchUnit gate:** test proves no cross-module repository/entity access
- [ ] Load table published: 500 RPS mixed, p50/p95/p99 for reads and writes separately
- [ ] Index lab artifacts: both `EXPLAIN` plans committed; regression quantified
- [ ] Pagination benchmark: cursor vs OFFSET at depth 1,000 — numbers, not vibes
- [ ] Concurrent double-cancel test passes deterministically (run it 20×)
- [ ] Failure drill timeline published (stop → detection → client behavior → recovery)
- [ ] ADRs written: *module boundaries*, *pagination strategy*, *pool sizing* —
      each answering "what failure forced this?"

## 6. AI guardrails

**Permitted:** "Review my V1 migration for index coverage against these query
patterns" · "My cursor pagination returns duplicates — here's my query, what am I
missing?" · "Interrogate my pool-sizing math."
**Banned:** "Generate the schema/migrations" · "Write the trip module."

## 7. Exit checklist

- [ ] All gates checked; numbers in PR description
- [ ] ADRs filed (continue numbering from ADR-002)
- [ ] Invariants: none activated yet — confirm INVARIANTS.md untouched
- [ ] Compared with `main`: ≥2 things you'd do differently, noted in journal
