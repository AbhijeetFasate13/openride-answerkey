# Guide 040 — Geospatial Matching & Dispatch

> **Status:** ready
> **Est. effort:** 25–30 hours
> **Prerequisites:** guides 030, 050 may be built in either order after this one

---

## 1. Goal & the forcing problem

**Goal:** rider requests a trip → system generates candidates via H3, scores them,
and **reserves exactly one driver** — deterministically, under concurrency — with an
offer/timeout/fallback loop.

**The forcing problem — the race that defines marketplaces:** two riders (or two
dispatch workers retrying) target the same driver within the same millisecond. If
your reservation is check-then-act (`SELECT status → if AVAILABLE → UPDATE`), both
read AVAILABLE and both win. The result: one driver, two trips, one furious rider,
and invariant **T-1 broken**. Additionally: scanning all 100k drivers per request is
O(n) per match at QPS — you need spatial indexing to generate *candidates*, not
answers, in microseconds.

This guide forces you to implement **four different concurrency strategies for the
same problem**, benchmark them under contention, and defend your choice with data.

**Before you build, answer in writing:**
- Why is check-then-act broken even inside a single transaction (hint: isolation
  levels)? Which level fixes it, at what cost?
- What is a lease, and why does every distributed lock secretly want one?
- Why might you deliberately choose the *slower* reservation strategy?

## 2. Research topics

Start from [`references/06-geospatial-h3.md`](../references/06-geospatial-h3.md) and
[`references/10-distributed-systems.md`](../references/10-distributed-systems.md):

- H3 cells & resolutions — *cell edge lengths per resolution; picking resolution for
  a search radius; k-rings vs discs*
- Candidate generation vs candidate scoring — *why filter cheap first*
- Optimistic concurrency control — *version columns, compare-and-swap on UPDATE,
  retry loops*
- `UPDATE ... WHERE status='AVAILABLE'` atomicity — *what single-statement CAS buys
  you; row locks held how long?*
- Leases & fencing tokens — *crashed holders, clock skew, why expiry must be server-side*
- `SET NX PX` in Redis — *what it guarantees and what it doesn't (Redlock debates)*
- Offer timeout & fallback — *driver never responds; next-candidate strategy*

## 3. Contracts (fixed)

### APIs

```
POST /api/v1/trips            → 202 {trip_id, status:"MATCHING", offered_driver_id?}
   body: {rider_id, pickup{lat,lng}, dropoff{lat,lng}, vehicle_type}
GET  /api/v1/trips/{id}       → 200 {status, driver_id?, eta_s?, offered_driver_id?}
POST /api/v1/drivers/{id}/offer-response
   body: {trip_id, accept: true|false}  → 202 | 409 if offer expired/taken
```

### Matching pipeline (all stages required)

1. **Candidate generation:** rider pickup → H3 cell (resolution from ADR-011;
   justify against radius contract: default search = cell + k-ring 2). Pull
   AVAILABLE drivers from hot state (guide 030's Redis).
2. **Filtering (cheap first):** vehicle type, availability, freshness (< 60s).
3. **Scoring:** haversine distance (primary), driver rating (tiebreak ≤ 0.05).
4. **Reservation:** one of four strategies (below); loser strategies fail fast.
5. **Offer loop:** hold reservation ≤ 15s awaiting driver accept → decline/timeout ⇒
   release + next candidate; candidates exhausted ⇒ trip EXPIRED.

### The four reservation strategies (implement ALL, behind one interface)

| # | Strategy | Mechanism |
|---|---|---|
| S1 | DB atomic CAS | `UPDATE drivers SET status='RESERVED', trip_id=? WHERE id=? AND status='AVAILABLE'` — check affected rows |
| S2 | Optimistic w/ version | `SELECT ... version` then `UPDATE ... WHERE version=?` + bounded retry |
| S3 | Redis lease | `SET reserve:{driver_id} trip_id NX PX 15000`; confirm into DB |
| S4 | Pessimistic lock | `SELECT ... FOR UPDATE` inside transaction, then update |

### Non-functional (at 500 concurrent trip requests, 5,000 AVAILABLE drivers)

- Candidate generation p99 ≤ 25ms
- Match assignment p99 ≤ 2s end-to-end (incl. simulated driver accept latency)
- Reservation throughput ≥ 200 reserves/s contended (same hot driver as contention target)
- Zero double-assignments. Ever. (T-1)

## 4. Build tasks

1. Integrate `com.uber:h3`; unit tests for cell/ring math. *Check:* known lat/lng →
   expected cell; ring enumeration correct.
2. Candidate generation + filtering over guide 030's hot state.
   *Check:* integration test — seeded drivers, only fresh+matching-type returned.
3. Scoring function + ordering. *Check:* deterministic tie-break test.
4. Trip lifecycle stub: create trip → MATCHING (full FSM lands in guide 050 — keep
   states minimal but real).
5. **S1** end-to-end incl. release-on-abandon. *Check:* concurrency harness below passes.
6. **S2**, **S3**, **S4** likewise. Same interface, swappable by config.
7. **Contention harness (the core artifact):** N=100 virtual riders all targeting a
   pool of 1..5 AVAILABLE drivers simultaneously; assert exactly-one-winner per
   driver, losers receive deterministic rejection < 100ms. Run each strategy 20×.
8. **Benchmark:** reservations/s per strategy at contention levels 1×, 10×, 100×.
   Publish table.
9. Offer loop: 15s timer, accept/decline endpoints, fallback to next candidate.
   *Check:* simulated no-response driver → second-best assigned within SLA.
10. **Failure drills:** (a) kill dispatch mid-reservation (S3): lease expires → driver
    returns to AVAILABLE automatically within TTL; (b) kill Postgres between Redis
    reserve (S3) and DB confirm → divergence detected, lease expiry reconciles —
    document exactly what state leaked and who repaired it.

**Don't-peek boundary:** implement all four strategies yourself before reading
Redisson's lock implementation or any Redlock critique — then read both and write the
ADR with their arguments included.

**Out of scope:** surge/pricing (guide 080+ territory), ETA beyond haversine, full
trip FSM transitions (next guide), Kafka events for assignments (guide 060).

## 5. Acceptance gates

- [ ] **T-1 proven:** contention harness (100 riders × 5 drivers, 20 runs × 4
      strategies) — zero double-assignments, ever
- [ ] Strategy benchmark table published (throughput + p99 at each contention level)
- [ ] Matching e2e p99 ≤ 2s @ 500 concurrent requests (table published)
- [ ] Candidate generation p99 ≤ 25ms
- [ ] Lease-expiry drill: abandoned S3 reservation self-heals within TTL
- [ ] Divergence drill (S3): Redis↔Postgres inconsistency documented + reconciled
- [ ] ADRs: *chosen reservation strategy (citing YOUR benchmark numbers)*, *H3
      resolution & search radius* — including why NOT distributed locks here

## 6. AI guardrails

**Permitted:** "Review my CAS update for lost-update races under READ COMMITTED" ·
"Here are my benchmark numbers — interrogate my methodology before I write the ADR."
**Banned:** "Implement strategy S3" · "Write the contention harness."

## 7. Exit checklist

- [ ] All gates checked; T-1 marked ACTIVE in INVARIANTS.md (proof method linked)
- [ ] ADRs filed
- [ ] Journal: which strategy surprised you, and why the slowest might still be right
- [ ] Compared with `main`
