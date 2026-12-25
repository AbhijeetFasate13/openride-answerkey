# AI Tutoring Lessons — Guide 000 (Setup & Environment)

> Companion to [`AI_TUTORING_PROTOCOL.md`](AI_TUTORING_PROTOCOL.md). One lesson per
> Build-Task concept per Guide 000. The learner's contracts and gates are unchanged;
> lessons teach, exercises are parts of the learner's real build. Not yet validated
> against a live run (protocol §5).

**Lesson index** (guide task → lesson):
1. Liveness vs readiness probes (tasks 3–4) — §1
2. Structured JSON logging (task 5) — §2
3. Graceful shutdown (task 6) — §3

---

## §1 Liveness vs readiness probes (tasks 3–4)

### Orient

Guide 000's forcing problem: numbers from an unreproducible environment are
worthless, and unprobed services can't be operated honestly. The two probes
pre-empt a specific production failure: your database blinks for 30 seconds, and
an orchestrator (Kubernetes, or a script that curls before routing) restarts
your *perfectly healthy process* because one endpoint reported "unhealthy."
The separation exists so that a dependency outage degrades your service's
*traffic* without killing its *processes*.

### Theory

Two different questions, two different endpoints:

- **Liveness** — "Is my process alive?" Answers with *no* external calls. If it
  fails, the fix is a restart. `GET /healthz → 200 {"status":"ok"}`.
- **Readiness** — "Should traffic be routed to me *right now*?" Answers with
  dependency checks. `GET /readyz → 200 {"status":"ready"}` or
  `503 {"status":"unavailable"}`. (503 is the conventional choice — unambiguous
  "temporarily unavailable, retry" semantics — but an orchestrator acts on any
  probe failure, not the specific code; the contract deliberately leaves the
  code to you, so decide and defend in your ADR.)

The failure each prevents (work the table):

| Scenario | /healthz | /readyz | Orchestrator action | Why right |
|---|---|---|---|---|
| DB down, app fine | 200 | 503 | stop routing traffic | process is fine; restart would make it worse |
| App deadlocked | 200→timeout | — | liveness fails → restart | only restart helps |
| Deploy mid-rollout | 200 | 503 then 200 | old pods keep serving | zero-downtime deploys |

Why the readiness check must *genuinely* probe Postgres: caching a "ready" answer,
or returning 200 because the *pool* is up, defeats the drill — the contract is
that a failed DB ⇒ non-200. The answer key probes with `SELECT 1` through the
real connection pool each call. Cheap here (one round-trip), and it tells the
truth.

Edge case: a probe timeout. A readiness check that hangs answers nothing —
the orchestrator's own timeout decides, and that's a different SLO than yours.
Bound the probe: if the DB check can't complete in ~2s, you are not ready.

### Check question (answer in writing before §1.4)

A Kafka consumer group member is happily processing messages while its database
is down. Its readiness endpoint returns 503. What happens to: (a) its HTTP
traffic, (b) its consumer loop, and (c) why is restarting the process (liveness
semantics) the wrong remedy for this failure?

### Worked example (different numbers from your exercise — do not copy)

A service with TWO dependencies — Postgres (pooled) and a payment PSP (remote):

```
t0    app starts, /healthz 200, /readyz 503 (both deps uninitialized)
t2s   DB probe OK      → readyz 200 (PSP probe still failing)
t5s   PSP probe OK     → traffic flows
t60s  PSP times out    → readyz 503; /healthz still 200; process stays up
t90s  PSP recovers     → readyz 200 again — zero restarts, ~30s degradation
```

Contrast the naive design (readiness = liveness, or liveness includes DB):
t60s would trigger a *restart* of a process that only needed its traffic
paused. Every restart drops in-flight requests and cold-starts caches — you'd
manufacture an outage out of a dependency blip.

### Exercise (Jira subtask — part of your real build)

**Title:** Separate liveness/readiness endpoints with a genuine DB probe
**Scope:** your own `HealthController` + readiness component from tasks 3–4.
**Done-when:**

1. `/readyz` returns 503 when Postgres is stopped (`docker stop`), 200 after
   `docker start` — measured, not assumed.
2. Failure drill #1 timeline recorded: stop → detection → recovery (the guide
   contract expects recovery without app restart).
3. A bounded probe: a DB check that hangs cannot hold the endpoint forever
   (pick and justify your own timeout budget in the ADR).
4. Feeds gate: "readyz 200 with DB up, non-200 with DB down."

### Rubric (self-score before asking for review)

- [ ] Explains the traffic-vs-process distinction without notes
- [ ] readyz flips on real DB outage, recovers without app restart (drill #1)
- [ ] Can name what restarting would have destroyed (in-flight requests, caches)
- [ ] ADR-002 drafted: why separate liveness vs readiness (template in docs/adr)
- [ ] Journal line: one thing the flip drill made you feel, not just know

### Last resort

After your own attempt: compare with answer key
`workspace/app/src/main/java/com/openride/common/web/HealthController.java`,
`workspace/app/src/main/java/com/openride/common/readiness/DatabaseReadiness.java`,
and `workspace/app/src/test/java/com/openride/common/HealthEndpointIT.java`.

---

## §2 Structured JSON logging (task 5)

### Orient

Guide 000's gate says logs must be JSON lines "parseable by `jq`." The forcing
problem: at 03:00 during an incident, `grep` over prose logs doesn't answer
"show me every WARN from the payment path in the last 5 minutes with their
trace ids." Structured logs make your log store *queryable* — fields, not
prose. The cost is one YAML property (modern Spring Boot); the discipline is
knowing what belongs in a field and what doesn't.

### Theory

A structured log line is a record, not a sentence. Every line carries at
minimum: timestamp, level, logger, message — plus the fields that make
incidents debuggable: correlation/trace ids where they exist.

Three properties that matter:

1. **One object per line** (JSON Lines). A pretty-printed multi-line JSON blob
   breaks every line-oriented tool: `grep`, `jq`, log shippers.
2. **Fields over interpolation.** `log.info("payment failed")` plus a
   structured field `payment_id` beats
   `log.info("payment " + id + " failed")` — the first is filterable
   (`jq 'select(.payment_id=="x")'`), the second is prose.
3. **Log *events*, not requests.** The gate's curl-check exists because the
   answer key's controller deliberately logs one INFO line per probe — Boot
   only logs what your code (or access logging) tells it to. Nothing logs
   `/healthz` by default; a test that expects a line after curl must make one
   happen (F-002's lesson: the gate as written fails under default Boot).

Edge case: log *volume* is a budget. A JSON line per probe at 10k RPS is fine;
at 100k RPS it's your biggest log bill. Guide 100 will teach sampling for
traces; the same economics apply to logs — log levels are your first sampler.

### Check question (answer in writing before §2.4)

Your `/readyz` fails 50% of the time for 10 minutes during an incident. Write
the `jq` filter you'd *want* to run against structured logs to count failures
by status — and explain which field makes that possible and where that field
would be absent if the app logged prose instead.

### Worked example (different numbers from your exercise — do not copy)

Given these three stdout lines from a service (not OpenRide's shape):

```json
{"ts":"2026-09-17T10:00:00Z","level":"INFO","logger":"a.b.C","msg":"boot ok"}
{"ts":"2026-09-17T10:00:01Z","level":"WARN","logger":"a.b.Db","msg":"pool low","active":15,"max":16}
{"ts":"2026-09-17T10:00:02Z","level":"ERROR","logger":"a.b.Db","msg":"insert failed","order_id":"o-9"}
```

The one-liners that make structure pay off:

```bash
tail -n +1 app.log | jq -c 'select(.level=="ERROR")'             # errors only
tail -n +1 app.log | jq -s 'group_by(.logger) | map({(.[0].logger): length})'  # lines per logger
tail -n +1 app.log | jq -r 'select(.order_id) | .order_id'       # extract a field
```

Then the trap: if line 2 had been
`log.warn("pool low: active=15 max=16")`, the second query is impossible —
`active` and `max` are inside the string, and every query becomes regex
archaeology. Fields first; the message is for humans reading one line, fields
are for machines reading a million.

### Exercise (Jira subtask — part of your real build)

**Title:** JSON-lines logging with a probe-level smoke check
**Scope:** your own controller + logging config from task 5.
**Done-when:**

1. Every app log line on stdout parses as one JSON object (`jq -c .` accepts
   each line; no pretty-printing).
2. Curl `/healthz` → exactly one new JSON line appears (your deliberate probe
   log, mirroring the F-002 annotation), and `jq .level` extracts it.
3. Your check question's query would run against your own log output — pick
   one field-based query, run it, paste the command + result in your journal.
4. Feeds gate: "Logs are JSON lines parseable by jq."

### Rubric (self-score before asking for review)

- [ ] Explains fields-vs-interpolation with an example query that prose can't do
- [ ] Probe produces exactly one parseable line (the F-002 trap — verify it!)
- [ ] Can name the volume trade-off of per-request logging
- [ ] Journal line: which query you ran and what it returned

### Last resort

After your own attempt: compare with answer key
`workspace/app/src/main/resources/application.yml` (`logging.structured.format.console: logstash`)
and `workspace/app/src/main/java/com/openride/common/web/HealthController.java` (the
deliberate `log.info` per probe).

---

## §3 Graceful shutdown (task 6)

### Orient

SIGTERM arrives when Kubernetes reschedules your pod, a deploy rolls, or an
operator types `docker stop`. The naive outcome: the JVM dies instantly, in-flight
requests die with it, callers see connection resets, and in-flight *money
writes* (guide 080 foreshadowing) may be half-applied. Guide 000's contract —
stop accepting, finish in-flight, exit < 30s — pre-empts that.

### Theory

The shutdown dance, in order:

1. **Stop accepting** new requests (listener closes; LB learns via readiness).
2. **Finish in-flight** work within a bounded window (Boot: `server.shutdown=graceful`
   + `spring.lifecycle.timeout-per-shutdown-phase`).
3. **Exit** — cleanly, inside the contract's 30s.

The numbers are load-bearing:

- **30s contract** vs readiness propagation: Kubernetes gives 30s grace by
  default (`terminationGracePeriodSeconds`) — your app must finish inside the
  window your orchestrator grants. Exit slower and you get SIGKILLed: all the
  cost of a hard kill, plus the disrespect of the contract.
- **Verify with a bounded slow endpoint** (contract: sleeps 5s). In-flight
  request + SIGTERM must complete with 200. A shutdown that *can't* complete a
  5s in-flight request can't be trusted with a 20s one.

Edge case — what *doesn't* finish: non-HTTP work (queue consumers, scheduled
jobs). `server.shutdown=graceful` covers the web layer only; anything with its
own lifecycle needs a `SmartLifecycle`/shutdown hook of its own. The contract
asks about "zero state" — a service with no in-flight writes still benefits:
connections close cleanly, callers get no RSTs, restarts don't re-process
half-done work.

### Check question (answer in writing before §3.4)

Your app receives SIGTERM while one request is sleeping 5s in `/dev/sleep` and
another is mid-INSERT into Postgres. Per the contract, what does the app do
with each — and what does `timeout-per-shutdown-phase` have to be for the
contract's "< 30s" to be honest?

### Worked example (different numbers from your exercise — do not copy)

A service with a 12s in-flight export job and `timeout-per-shutdown-phase: 20s`:

```
t0   SIGTERM → listener stops; readiness flips 503 (LB drains)
t0+2 LB stops routing (poll interval)
t12  in-flight request (started t0) completes with 200
t12  JVM exits 0 — total 12s < 20s window < 30s contract ✓
```

Failure variant: same setup, in-flight request needs 25s. The 20s window
expires at t20 → context closes anyway → request dies with a broken pipe, JVM
exits ~t20-21. The contract numbers exist to force this decision: window must
cover your *longest legitimate in-flight work*, and both must fit inside the
orchestrator's grace period. A 30s window under a 30s grace is not a
coincidence you may break silently.

### Exercise (Jira subtask — part of your real build)

**Title:** Graceful shutdown verified by a real SIGTERM drill
**Scope:** your own config + `/dev/sleep`-style endpoint from task 6.
**Done-when:**

1. Config: graceful shutdown enabled via the two Spring properties
   (server-level shutdown mode + lifecycle phase timeout) — values you choose
   and defend in one sentence each against the contract's 30s bound.
2. Drill: start sleep request → SIGTERM → request completes 200 → JVM exits 0
   inside the contract window (measure wall time).
3. Test exists proving the in-flight-completes behavior (the answer key's
   GracefulShutdownIT does this with a real boot + SIGTERM).
4. Feeds gate: "SIGTERM during in-flight request: request completes, exit
   code 0, < 30s."

### Rubric (self-score before asking for review)

- [ ] Can recite the three-step dance and why the order matters
- [ ] Drill measured: request completed 200, exit 0, wall time recorded
- [ ] Can explain what readiness 503 during drain does for callers
- [ ] ADR/journal: why 30s window and not 5s or 300s
- [ ] Journal line: what surprised you about what SIGTERM does NOT do (hint: it
      doesn't kill; it *asks*)

### Last resort

After your own attempt: compare with answer key
`workspace/app/src/main/resources/application.yml` (shutdown keys) and
`workspace/app/src/test/java/com/openride/common/GracefulShutdownIT.java`.
