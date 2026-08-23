# Guide 020 — Caching & Rate Limiting

> **Status:** ready
> **Est. effort:** 12–15 hours
> **Prerequisites:** guide 010

---

## 1. Goal & the forcing problem

**Goal:** Redis cache-aside on hot reads with correct invalidation, stampede defense,
negative caching — plus per-client token-bucket rate limiting with honest HTTP
semantics.

**The forcing problem:** two failures, both invisible until real traffic:

1. **Cache stampede** — your hottest key expires while 1,000 concurrent readers are
   in flight. All 1,000 miss simultaneously and hit PostgreSQL. Your database
   survived every functional test; one expiry instant melts it. TTL alone does not
   save you.
2. **Unbounded clients** — one buggy integration loop (or one attacker) issuing
   10k req/s degrades *every other client*. Fairness requires enforcement at the
   edge, and the response must tell the client how to behave (headers), not just
   reject it.

**Before you build, answer in writing:**
- Why does cache-aside + TTL still allow stampedes?
- What data may live only in Redis, and what must never?
- Why must rate limiting be shared across replicas instead of per-instance?

## 2. Research topics

Start from [`references/04-redis-caching.md`](../references/04-redis-caching.md):

- Cache-aside vs write-through vs write-back — *consistency and failure cost of each*
- Single-flight / request coalescing — *how do 1,000 misses become exactly 1 load?*
- Negative caching — *what does caching "not found" protect you from?*
- Hot key detection & mitigation — *what happens when one key gets 50% of traffic?*
- Token bucket vs sliding window counter vs fixed window — *what does each algorithm
  get wrong at window boundaries or bursts?*
- Distributed rate limiting — *atomicity across replicas (Lua/Redisson/Bucket4j)*

## 3. Contracts (fixed)

### Caching behavior

| Read path | Strategy | TTL | Invalidation |
|---|---|---|---|
| `GET /users/{id}` | cache-aside | 300s ± jitter | delete-on-write |
| `GET /drivers/{id}` (incl. vehicles) | cache-aside | 120s ± jitter | delete-on-write |
| `GET /drivers/{id}` **miss on deleted driver** | negative cache | 60s | delete-on-recreate |

- Jitter: TTL randomized ±10% — contract, not suggestion (why? answer in ADR)
- On write paths (`PATCH`/`POST` that mutate a cached entity): invalidate **after
  commit**, never before
- Stampede guard: concurrent misses for the same key produce **exactly one**
  underlying load (single-flight); all waiters receive the same value

### Rate limiting

```
Scope:   per API key (header X-Api-Key; unauthenticated = IP-based)
Default: capacity 50 tokens, refill 25 tokens/sec
Response headers (every response, limited or not):
  X-RateLimit-Limit: <capacity>
  X-RateLimit-Remaining: <tokens left>
  X-RateLimit-Reset: <unix seconds until full>
On exhaustion: 429 + Retry-After: <seconds>
State store: Redis (shared across replicas) — atomic consume, no read-modify-write races
```

### Non-functional

- Cached reads p99 ≤ 10ms (vs guide 010's 50ms uncached) at 500 RPS
- Hit ratio ≥ 90% under the benchmark mix below
- Rate limiter adds ≤ 3ms p99 overhead

## 4. Build tasks

1. Add Redis to compose healthchecks already exist; add app dependency + config.
   *Check:* integration test round-trips a key.
2. Cache-aside wrapper (generic, injectable loader) with TTL jitter.
   *Check:* second read within TTL performs zero DB queries (assert via query count).
3. Delete-on-write invalidation hooked into user/driver mutation paths.
   *Check:* update → next read reflects new value within one TTL-less miss.
4. Negative caching for missing drivers. *Check:* 100 sequential GETs of a bogus id →
   exactly 1 DB query total.
5. **Single-flight loader.** *Check:* the stampede test below passes.
6. Token-bucket limiter in Redis (atomic script or library). Wire as filter/interceptor;
   emit contracted headers. *Check:* burst of 100 requests from one key → first ~50
   pass, rest 429 with valid `Retry-After`; bucket refills over time.
7. Benchmark harness: mixed workload where 5% of keys absorb 40% of traffic (skew).
   Record before/after table (guide 010 numbers vs now).
8. **Stampede drill:** expire the hot key manually while 1,000 virtual users read it
   concurrently → assert exactly 1 DB load occurred (query counter), all responses
   correct.

**Don't-peek boundary:** implement single-flight yourself (task 5) *before* reading
Caffeine's internals — then compare and note differences in your journal.

**Out of scope:** distributed lock libraries (guide 040 compares them properly),
write-through/write-back implementations (you'll justify choosing against them in an
ADR), geo features.

## 5. Acceptance gates

- [ ] Cached p99 ≤ 10ms; hit ratio ≥ 90% under skewed benchmark mix (table published)
- [ ] **Stampede drill:** 1,000 concurrent readers on expired hot key → exactly 1 load
- [ ] Negative-cache drill: repeated 404s generate no repeat DB queries within TTL
- [ ] Rate-limit drill: burst → 429s with correct headers; recovery after refill;
      two replicas share one budget (prove by running two instances against one Redis)
- [ ] Invalidation drill: mutate → stale read impossible (test asserts post-commit
      invalidation ordering)
- [ ] ADRs: *cache strategy & TTL policy*, *rate-limit algorithm choice* — including
      the algorithms you rejected and the exact failure each would have allowed

## 6. AI guardrails

**Permitted:** "Review my Lua script for atomicity under concurrent consumers" ·
"My hit ratio is 70% under skew — interrogate my key design." · "Is my Retry-After
math right?"
**Banned:** "Implement the token bucket" · "Write the single-flight loader."

## 7. Exit checklist

- [ ] All gates checked; before/after benchmark table published
- [ ] ADRs filed
- [ ] Journal: what Caffeine/Bucket4j do differently from your implementation
- [ ] Compared with `main`; noted ≥2 divergences
