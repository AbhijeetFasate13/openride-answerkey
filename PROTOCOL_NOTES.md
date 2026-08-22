# Validation Protocol Notes — Guide 000 (recorded BEFORE implementation)

Subject: `ORIGINAL_GUIDE.md` = byte-copy of `openride/docs/guides/000-setup-environment.md`
SHA256: see `ORIGINAL_GUIDE.sha256` — this file must never change during validation.

Scope decision: the OpenRide curriculum contains 16 guides (~months of work). This
validation run executes the full protocol (Phases 1–11) against **Guide 000 only**.
Guides 010+ are queued for subsequent agent sessions — see SESSION_CONTEXT.md.

---

## 1. What the guide claims will be built

- A reproducible dev environment: JDK 21+, Maven 3.9+, Docker + Compose v2, verified
  by `make verify-env`
- Dev dependencies via provided `deploy/compose/dev.yml`: PostgreSQL 16
  (openride/openride/openride on :5432) and Redis 7 (:6379), both healthchecked;
  `make up/down/nuke` lifecycle; data survives `down`, destroyed by `nuke`
- A Spring Boot app under `app/` (single module; web + actuator + jdbc starters,
  PostgreSQL driver):
  - `GET /healthz` → 200 `{"status":"ok"}` (liveness)
  - `GET /readyz` → 200 `{"status":"ready"}` when DB reachable; **non-200** when not
  - Structured JSON logs on stdout (timestamp, level, logger per line; jq-parseable)
  - Graceful shutdown: SIGTERM stops accepting, in-flight requests finish (verified
    with a ~5s slow endpoint), process exits < 30s
- Tests incl. "readyz degrades when DB down"; `make test` green from clean checkout
- CI workflow running on every push/PR

## 2. Prerequisites the guide assumes (stated or implicit)

- Stated: toolchain per §3 table
- Implicit: a GitHub remote for task 8 ("Push. Confirm CI green"); `jq` for the JSON
  gate; familiarity with reading compose YAML; the openride repo scaffold itself
  (Makefile, dev.yml, CI workflow) exists at start state

## 3. Relevant versions / environment of THIS validation run

- macOS (darwin), Apple Silicon; Docker Desktop w/ Compose v2.40.0
- JDK 25 LTS (contract allows "21 or later LTS"), Maven 3.9.11, git 2.42
- Spring Boot version: learner's choice within "3.3+" — must also tolerate JDK 25
- k6: NOT installed (guide marks it optional until guide 110)

## 4. Expected final behavior / completion definition

All §5 acceptance gates checked, including failure drill #1 (stop Postgres mid-run →
observe endpoints → restart Postgres → document recovery), plus exit-checklist
artifacts (journal answers, ADR-002 draft).

## 5. Objectively testable claims

1. `make verify-env` exits 0 with success banner
2. `make up` leaves both services healthy (`make ps`)
3. `/healthz` returns exactly 200 + contracted body
4. `/readyz` returns 200 with DB up; non-200 with DB down (drill + tests)
5. Logs are JSON lines parseable by `jq .level`
6. SIGTERM during an in-flight slow request: request completes 200; exit < 30s
7. `make test` green from clean checkout
8. Data survives `make down`; `make nuke` destroys it
9. Failure drill #1 recovery behavior observed & documented

## 6. Ambiguities / underspecifications noticed BEFORE implementation
(recorded now; fixes only via FAILURE_LOG when they bite)

- A-01: Task 8 says run `make test`, but scaffold Makefile runs `mvn -B verify` from
  repo ROOT while guide 000 creates only `app/pom.xml` (root pom is deferred to guide
  010 task 1). Suspected contradiction — confirm live.
- A-02: The CI workflow shipped in the scaffold runs Maven from root too — same
  suspected contradiction.
- A-03: `/readyz` non-200 status code unspecified (404? 503? …). Learner choice needed.
- A-04: Contract lists actuator as a starter but contract paths are custom
  `/healthz`,`/readyz` — use actuator probes remapped, or hand-rolled controllers?
  Unspecified.
- A-05: Graceful-shutdown test endpoint path unspecified ("add a test endpoint that
  sleeps 5s").
- A-06: How the app locates PostgreSQL (URL/credentials config) is never stated —
  must match compose contract implicitly.
- A-07: Acceptance gate says run "`make up --wait`" — `--wait` is already baked into
  the `up` target; passing it to make looks like a make-syntax error. Wording bug.
- A-08: Task 8 requires push + green CI; this validation is forbidden from pushing
  (user constraint). Deviation handling required.
- A-09: "Structured JSON logs" mechanism unspecified (Boot ≥3.4 has native structured
  logging; older needs logstash encoder). Version-dependent choice.

## 7. Success criteria for the VALIDATION itself

- Every gate above actually executed with recorded evidence (no invented results)
- All failures logged before fixes; guide-caused vs implementer-caused distinguished
- Reference implementation passes its own suite from clean clone
- ORIGINAL_GUIDE.md untouched (sha256 re-verified at report time)
