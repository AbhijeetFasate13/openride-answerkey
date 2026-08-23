# Guide 020 — Caching & Rate Limiting (ANNOTATED)

> ⚠️ annotations added during validation (FAILURE_LOG F-020-01…06). Original text
> preserved in ORIGINAL_GUIDE_020.md (SHA256-pinned). Read that file for the clean
> spec; only deviations/hints appear here, section by section.

## §4 task 1 — Redis dependency + config

⚠️ **Validation note (F-020-01 + correction)**
Observed: adding the Redis dependency triggered a full recompile and an unrelated
existing file failed with `cannot find symbol: class Primary` on `org.springframework.beans.factory.annotation.Primary`.
First diagnosis (corrupted ~/.m2 spring-beans jar) was WRONG — withdrawn per protocol
rule 13 after checksum verification proved the artifact authentic. `@Primary` lives in
`org.springframework.context.annotation`, not `beans.factory.annotation`.
Hint 1: before purging any cached jar, verify its checksum against Central
(`shasum -a 1 …jar` vs published SHA1).
Lesson: "cannot find symbol" on a famous class usually means YOUR import, not Maven.

## §4 task 5 — single-flight loader

⚠️ **Validation note (F-020-02)**
Observed: the LEADER path completed the slot with the loader's error, then read a
normally-completed future's `.value()` → returned null to the leader while waiters
correctly propagated the exception. Diagnostic capture (`RETURNED value=null`) proved it.
Hint 1: trace both roles (leader vs waiter) through completion separately.
Fix: one unified flow — leader loads, completes slot, explicitly rethrows its own
error; waiters join and unwrap. No code path can now masquerade an error as null.

⚠️ **Validation note (F-020-03) — the stampede gate as literally written is untestable**
Observed: 1000 concurrent readers produced 11 loads, not 1. Cause: with a ~1ms real
loader, thread-pool scheduling spread arrivals well past key repopulation — single-flight
coalesces only OVERLAPPING misses; late arrivals are legitimately fresh lookups.
The guide says "1000 concurrent readers → exactly 1 load" but prescribes no mechanism
to guarantee simultaneity.
Fix: deterministic test seam — `user-cache-loader-delay-ms` property sleeps the miss-path
load under test only; stampede IT pins it at 250ms so all arrivals overlap the flight.
Hint: any gate asserting "exactly N" needs control over timing, not just volume.

## §5 gates — benchmark mix

⚠️ **Validation note (harness hygiene, F-010-06 carry-over into 020)**
The §4 task 7 contract ("5% of keys absorb 40% of traffic") is precise — honor it.
An earlier easier mix (95% single hot key @ 400 rps) was replaced by the contracted
universe-1000/top-5%-take-40% @ 500 rps harness (`loadtest/cache-mix.js`). Results:
Run A p99 0.99ms / hit ratio 99.96%; Run B p99 0.72ms → limiter overhead ≈ 0.
Table: docs/loadtest/BASELINE.md guide-020 section.

## §4 task 6 — Redis token-bucket limiter

⚠️ **Validation note (F-020-04)**
Observed: EVERY request got 429 even at capacity=1,000,000. Root cause: Lua returned
`{allowed(number), tostring(remaining), tostring(reset)}` — Spring deserialized `allowed`
as Long while Java compared `"1".equals(result.get(0))` against a String → permanent
mismatch. Secondary bug: filter hardcoded X-RateLimit-Limit to "50" instead of reading
the configured capacity.
Hints: Hint 1 — log the raw script result type on the first request. Hint 2 — mixed-type
Lua replies are the classic Redis-scripting trap; make every reply element a string
(`tostring`) and parse in Java.
Note: an oversized test-capacity override turned what would have been a silent
invariant violation into a loud one — loud beats silent.

## §5 rate-limit drill — two-replica shared budget

⚠️ **Validation note (F-020-05)**
Observed: 70 sequential curls → 70/70 allowed. Cause: sequential curls ≈ 15 req/s,
UNDER the 25/s refill; the token bucket correctly never emptied. Same harness mistake
class as F-020-03 (submission count ≠ concurrency), now in shell form.
Fix: fire 160 requests in parallel across both ports so arrival (~200/s) dwarfs refill;
assert combined allowed ≤ 90, rejected > 0, BOTH ports produced 429s.
Measured: 56 allowed / 104 rejected, rejections split 54/50 across :8080/:8081.

## Harness hygiene

⚠️ **Validation note (F-020-06)**
An exported `COMPOSE_PROJECT_NAME=cr010` from earlier clean-room isolation persisted in
the long-lived shell; every later `make up`/`make seed` transparently targeted the wrong
compose project (port conflicts, wrong-database seeds). Hardened in the Makefile:
`COMPOSE := docker compose -p compose -f deploy/compose/dev.yml` — scripts immune to
ambient env. Clean-room runs MUST unset COMPOSE_PROJECT_NAME or rely on this pin.

## Contract quirk (pre-registered A-203, documented limitation)

§3 invalidation contract references mutation paths that do not exist yet: guide 010's
API has only creates (no PATCH/update endpoints). Delete-on-write evict hooks are wired
at register/addVehicle; full PATCH-case invalidation lands when update endpoints exist.
Not a failure — recorded so learners don't invent endpoints the contract never asked for.

## Environment traps worth pre-loading

- macOS has NO `setsid`; plain `nohup java -jar … &` DOES survive across tool calls.
- The app's own limiter throttles warm-up scripts (cap 50 / refill 25): pace warm-ups OR
  boot with oversized test capacity (see Run A method notes).
- Redis outlives the JVM (dev container persists keys): read actuator counters as deltas
  around a measured window, never absolutes.
