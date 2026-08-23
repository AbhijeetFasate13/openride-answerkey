# ADR-011 — H3 resolution & search radius for candidate generation

Date: 2026-08-23 · Status: accepted · Run: guide 040 validation

## Context

Candidate generation must convert a rider pickup into an H3 cell + k-ring 2 and
pull AVAILABLE drivers from guide 030's hot state. The contract leaves the
resolution open ("resolution from ADR-011; justify against radius contract") —
and, notably, never states the actual default search radius in meters (see
PROTOCOL_NOTES_040 A-405). The choice trades cell granularity against Redis
work per match.

## Decision

**Resolution 8** (average hex edge ≈ 461 m) with **k-ring 2**, realized over the
geo-set as `GEOSEARCH BYRADIUS R` where **R = k·√3·e + e ≈ 2.06 km** — the
covering radius of the k-ring disc (farthest center-to-center distance
k·√3·e plus one edge of boundary margin). Verified by unit test:
every center in ring(origin, 2) lies within R of origin.

## Rationale

- Res 8 cells (~11.7 km² area... conservatively: inradius ~400 m) make
  "cell + k-ring 2" ≈ a 2 km search neighborhood — the urban dispatch scale the
  rest of the curriculum implies (nearby default radius_m = 2000 in guide 030).
- Finer (res 9, e≈174 m): same coverage needs k=5–6 rings; more cells to
  enumerate for zero benefit since we don't cache per-cell aggregates.
- Coarser (res 7, e≈1.22 km): k-ring 2 overshoots to ~6.4 km; matching quality
  degrades (haversine scoring then rejects most candidates anyway).
- The GEOSEARCH realization avoids maintaining a per-driver→cell index; the geo
  set is guide 030's existing hot structure and GEOSEARCH is O(log n + radius).
- Candidate cap: nearest 64 per request (sortAscending().limit(64)) — ample for
  scoring, bounds the pipelined hash fetch and keeps p99 within gate
  (measured 15.57 ms ≤ 25 ms at 20k-driver pool; docs/matching/benchmark.md).

## Consequences / successor concerns

- Ghost members (expired pos hash, live geo entry) are skipped by the hash-TTL
  check; periodic cleanup can be added when geo-set size matters.
- If surge pricing (guide 080+) needs smaller dispatch circles, revisit res 9
  with dynamic k-rings rather than re-indexing.
