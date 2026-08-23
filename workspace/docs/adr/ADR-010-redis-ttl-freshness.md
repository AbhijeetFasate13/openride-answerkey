# ADR-010 — Redis TTL / freshness design for driver hot state

Date: 2026-08-23 · Status: accepted · Run: guide 030 validation

## Context

Hot state (latest position + availability + last_seen) must self-expire so riders
never see ghosts: a driver who stops sending is invisible within a bounded window.
Contract: TTL 90s per key. Redis GEO members have no TTL, so the geo set can
contain "ghost" members whose hash expired.

## Decision

1. Per-driver pos hash `pos:<driverId>` holds {lat, lng, ts, avail, type} with
   TTL 90 s, refreshed on EVERY accepted write (location frame or flip).
2. Freshness = TTL expiry, not a sweeper thread. Nearby filters candidates whose
   hash is missing/expired (geo ghost) or whose availability ≠ available.
3. Monotonic ts enforced ATOMICALLY in the write Lua script
   (`HGET ts → reject if incoming ≤ stored`) so concurrent writers can never
   regress freshness; the same script does HSET+GEOADD+PEXPIRE in one atomic unit.
4. Availability flips write Postgres FIRST (truth), then Redis flag; a crash in
   between leaves Redis stale-but-expiring within 90s — never durable loss.
   Flip durability proven by the flush-all drill.
5. No background reaper in this stage: ghosts cost one pipelined miss each and
   the geo set grows only with drivers seen since boot; a ZREM-on-expiry sweep
   is deferred until guide 040 (matching) if scan pressure appears.

## Rejected alternatives

- Separate keys per field: 5× TTL refresh traffic, no benefit.
- Sweeper thread scanning hashes: moves correctness into polling; expiry already
  gives bounded staleness with zero moving parts.
- Storing availability ONLY in Postgres: nearby would need a PG join per read —
  violates hot-state purpose.

## Consequences

- Worst-case ghost visibility after silence: exactly 90 s (+ writer lag), proven
  by IT shortening TTL.
- F-030-02 lesson encoded: TTL arithmetic lives in ONE place (LocationStore)
  with explicit ms conversion.
