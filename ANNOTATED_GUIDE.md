# Guide 000 — Setup & Environment (ANNOTATED)

> Annotations marked ⚠️ were added during validation (see FAILURE_LOG.md for full
> evidence). Original instructions are untouched. Hints are tiered: try Hint 1 before
> reading further. F-xxx references point into FAILURE_LOG.md.

> **Status:** stable
> **Est. effort:** 4–6 hours
> **Prerequisites:** none

---

## 1. Goal & the forcing problem

**Goal:** a reproducible development environment and a minimal Spring Boot service
skeleton with production hygiene from line one, verified by CI.

**The forcing problem:** every later guide publishes *measured numbers* (latency,
throughput, recovery time). Numbers produced on an unreproducible environment are
worthless — "works on my machine" is the first distributed-systems failure you must
eliminate, before you even have distribution. A second failure this stage pre-empts:
services without health probes, structured logs, or graceful shutdown cannot be
operated or load-tested honestly in any later stage.

**Before you build, answer in writing:**
- Why does a `/healthz` endpoint need to exist before there is anything to check?
- What does "graceful shutdown" protect when your service has zero state?

> ⚠️ Validation note
> Observed: these questions have real answers you'll *feel* by §4's end — e.g., your
> readyz flip drill will show why liveness/readiness separation keeps Kubernetes from
> restarting a healthy process just because its database blinked.
> Hint 1: write your answers now and revisit them after the failure drill.

## 2. Research topics

Research until you can answer each question aloud:

- **JDK 21 LTS & virtual threads** — what problem do virtual threads solve compared
  to platform threads? What is a carrier thread?
- **Spring Boot autoconfiguration** — what actually happens at startup? How would
  you inspect it (`--debug`)?
- **Docker Compose healthchecks** — what does `depends_on: condition: service_healthy`
  guarantee — and what does it *not* guarantee about application readiness?
- **Graceful shutdown (SIGTERM)** — what is the difference between liveness,
  readiness, and startup probes? What should a service do between SIGTERM and exit?
- **Structured (JSON) logging** — why do machines prefer JSON lines over human text?
- **Conventional Commits** — why does history format matter for automation?

> **Curated starting points:** [`references/00-foundations.md`](../references/00-foundations.md) ·
> [`references/01-java-jvm-concurrency.md`](../references/01-java-jvm-concurrency.md) ·
> [`references/02-spring-boot.md`](../references/02-spring-boot.md)

> ⚠️ Validation note (F-002 context)
> Observed: Spring Boot ≥3.4 ships native structured logging — no extra encoder
> needed. Older Boot versions require `logstash-logback-encoder` + a custom
> logback-spring.xml.
> Hint 1: search "spring boot structured logging" before adding any dependency.
> Hint 2: one YAML property enables it; find it on the Boot reference page.

## 3. Contracts (fixed)

### Environment contract

| Tool | Version | Verify |
|---|---|---|
| JDK | 21 or later LTS (Temurin recommended) | `java -version` |
| Maven | 3.9+ | `mvn -v` |
| Docker + Compose v2 | recent stable | `docker compose version` |
| git, make | any recent | — |

Run `make verify-env` — it must end with `Toolchain ready.`

### Dev dependencies contract (`deploy/compose/dev.yml`, provided)

- PostgreSQL 16 on `localhost:5432`, db/user/pass `openride/openride/openride`,
  healthcheck via `pg_isready`
- Redis 7 on `localhost:6379`, healthcheck via `redis-cli ping`
- `make up` → both report healthy; data survives `make down`; `make nuke` destroys it

### Application contract (what YOU build in `app/`)

```
GET /healthz   → 200 {"status":"ok"}          (liveness)
GET /readyz    → 200 {"status":"ready"}       (readiness; fails if DB unreachable)
```

- Structured JSON logs to stdout (one object per line, incl. timestamp, level, logger)
- Graceful shutdown: on SIGTERM the app stops accepting new requests, finishes
  in-flight ones (verify with an artificial slow endpoint), exits < 30s
- `mvn -B verify` green from clean checkout
- CI workflow runs on every push/PR

> ⚠️ Validation notes (decisions you must make — the contract deliberately leaves room)
>
> **Non-200 for readyz (F/A-03):** unspecified which code. Chosen in validation:
> **503 SERVICE_UNAVAILABLE** with body `{"status":"unavailable"}`.
> Hint 1: which class of status does an orchestrator act on automatically?
>
> **How the app finds PostgreSQL (A-06):** never stated anywhere in the guide.
> Chosen: `application.yml` defaults matching the compose contract exactly
> (`jdbc:postgresql://localhost:5432/openride`, openride/openride), overridable via
> `SPRING_DATASOURCE_*` env vars.
> Hint 1: reread the compose file's environment block; mirror those values.
>
> **Actuator vs hand-rolled endpoints (A-04):** starter list includes actuator but the
> contract paths are `/healthz`,`/readyz`. Chosen: plain `@RestController`; actuator
> stays at defaults (harmless). Either is defensible — write your reasoning down.
>
> **Slow-endpoint path (A-05):** unspecified. Validation used `POST /dev/sleep?ms=…`
> bounded to 30s. Any path works; make it interruptible (`Thread.sleep`).

## 4. Build tasks

1. Install toolchain; run `make verify-env`. — *check: script prints all ✓*
2. Read `deploy/compose/dev.yml` top to bottom. Explain every line to your rubber duck.
   Run `make up`, then `make ps`. — *check: both services healthy*
3. Create the Spring Boot app in `app/` (use start.spring.io if you like — scaffolding
   via Initializr is tooling, not AI-generated learning content): single module,
   Java 21, web + actuator + jdbc (Postgres driver) starters.
4. Implement `/healthz` and `/readyz` per contract. `/readyz` must genuinely probe
   PostgreSQL (a failed DB ⇒ non-200). — *check: `make up && make nuke` mid-run flips
   readyz to non-200, back to 200 after `make up`*
5. Enable JSON structured logging. — *check: `curl localhost:8080/healthz` produces a
   parseable JSON log line; `jq .level` works on it*
6. Configure graceful shutdown; add a test endpoint that sleeps 5s. Send SIGTERM
   during an in-flight request. — *check: response completes, process exits cleanly*
7. Write `app/pom.xml` tests: context loads, readyz degrades when DB is down
   (Testcontainers or mock — justify in journal).
8. Run `make test`. Push. Confirm CI green.

**Out of scope:** no business domain yet (no riders/drivers/trips), no Redis usage in
the app, no metrics/tracing beyond actuator defaults, no Kubernetes.

> ⚠️ Validation notes, task by task:
>
> **Task 2:** container names get the prefix of the compose *project* (directory-derived,
> here `compose-postgres-1`) — scripts/drills should resolve IDs via
> `docker compose ps -q postgres`, never hardcoded names.
>
> **Task 4 (verified working):** with Hikari default settings the flip takes a few
> seconds (pool must notice dead connections); expect WARN lines from Hikari while
> down — that's normal and itself instructive. Recovery after DB return happened in
> ~6s **without** app restart (drill evidence).
>
> **Task 5 (F-002):** ⚠️ as literally written, this check FAILS: curling `/healthz`
> produces **no log line** under default Boot — nothing logs per-request. The JSON
> format itself is fine (any app log line proves it).
> Hint 1: after curling, look at your log output — did anything appear?
> Hint 2: Boot only logs what your code (or access logging) tells it to.
> Full fix: add one `log.info(...)` in your controller, then `tail -1 log | jq .level`.
>
> **Task 7 trap (F-004):** classes named `*IT` are NOT run by Surefire — they need the
> maven-failsafe-plugin bound to `integration-test`+`verify`. Watch the "Tests run"
> counts: silent skips still print BUILD SUCCESS.
> Hint 1: count your authored test methods vs the reported total.
>
> **Task 8 (F-001):** ⚠️ `make test` runs `mvn -B verify` at REPO ROOT — where Stage 0
> has no pom (root pom arrives in guide 010). You'll hit
> `MissingProjectException … no POM in this directory`.
> Hint 1: read the error twice — it says the truth.
> Hint 2: Maven can aggregate modules without being their parent.
> Full fix: minimal root `pom.xml`, `<packaging>pom</packaging>`, `<modules>[app]`.
> Also note: pushing requires a remote; CI-green claims need either a push or local
> execution of the exact CI step (validation ran `mvn -B -ntp verify` locally).

## 5. Acceptance gates

- [ ] `make verify-env` ends with `Toolchain ready.`
- [ ] `make up --wait` healthy; `make nuke` then `make up` restores fresh state
- [ ] `/healthz` 200; `/readyz` 200 with DB up, non-200 with DB down
- [ ] Logs are JSON lines parseable by `jq`
- [ ] SIGTERM during in-flight request: request completes, exit code 0, < 30s
- [ ] `mvn -B verify` green; CI green on push
- [ ] **Failure drill #1:** `docker stop` the Postgres container while the app runs →
      observe behavior of both endpoints → restart container → app recovers without
      app restart (or document precisely why not, in your journal)

Publish in your PR/journal: nothing to benchmark yet — but record the drill timeline
(stop → detection → recovery).

> ⚠️ Validation note (F-005): the gate "`make up --wait`" is broken syntax — `--wait`
> already lives inside the Makefile recipe; passing it again makes GNU make exit with
> `unrecognized option`. Just run `make up`.
> Measured drill timeline (validation machine): stop → readyz 503 within ~3s →
> restart Postgres → readyz 200 again ~6s after injection, zero app restarts.
> SIGTERM gate measured: in-flight POST completed 200; JVM exited 4–5s after TERM.

## 6. AI guardrails

**Permitted:** "My /readyz returns 200 while Postgres is stopped — here's my config,
what am I misunderstanding about readiness?" · "Review my graceful-shutdown test."
**Banned:** "Create the Spring Boot project for me" · "Write the readiness probe."

## 7. Exit checklist

- [ ] All gates above checked
- [ ] Journal entry: answers to §1 questions + drill timeline
- [ ] ADR-002 drafted by you: *"Why separate liveness vs readiness"* (template in
      `docs/adr/TEMPLATE.md`)
- [ ] Compared with `main`: note ≥2 differences in approach and why

> ⚠️ Validation note: the reference implementation in `workspace/` is that answer key —
> consult AFTER attempting. Two intentional divergences from a naive reading are worth
> hunting: (1) why there's a root `pom.xml` earlier than guide 010 suggests, (2) why a
> controller logs one INFO line per probe.
