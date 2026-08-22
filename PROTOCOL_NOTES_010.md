# Validation Protocol Notes — Guide 010 (recorded BEFORE implementation)

Original: `ORIGINAL_GUIDE_010.md` · SHA256 ef6280b9…3333c (pinned in .sha256 file)

## What the guide claims will be built

Users / drivers / vehicles / trip-requests modular monolith on PostgreSQL 16:
Flyway V1 migration producing the contracted schema exactly, REST API per contract,
RFC 7807 errors, cursor pagination (cap 100), enforced package boundaries via an
ArchUnit gate, seeder (`make seed`: 10k users / 2k drivers / 3k vehicles / 50k trips),
500 RPS mixed-load baseline table, EXPLAIN index lab artifacts, DB-stop failure drill,
ADRs for module boundaries / pagination / pool sizing.

## Prerequisites assumed

Guide 000 completed (toolchain, compose stack, app skeleton, root pom exists from
F-001 fix — guide 010 task 1 says "Root pom.xml + app module", which now partially
pre-exists; annotate, don't silently skip).

## Versions / environment this run

Same machine: JDK 25 LTS, Maven 3.9.11, Boot 3.5.4, Docker Compose v2.40, PG16-alpine.
k6 NOT installed; guide allows "k6 or equivalent".

## Objectively testable claims

1. `mvn verify` green incl. Testcontainers suite running V1 migration
2. Full REST contract behaves as specified (status codes incl. 409/404/422)
3. Concurrent double-cancel: exactly one 200 across 20 runs
4. Pagination: no dups/gaps over ≥1000 rows; deep-page cost flat vs OFFSET; limit≤100
5. ArchUnit gate fails on cross-module infra/domain access
6. `make seed` produces contracted row counts
7. Baseline load table at 500 RPS mixed 80/20 (reads p99≤50ms, writes p99≤120ms)
8. EXPLAIN plans committed (with/without each index)
9. Drill: stop PG mid-burst → clients see 5xx, zero partial rows, clean recovery

## Ambiguities noticed BEFORE implementation (fix only when they bite)

- A-101: schema uses CITEXT but no instruction to create the extension → predicted
  migration failure on vanilla PG16.
- A-102: persistence style unspecified (JPA/JDBC/jOOQ). Choice: plain JDBC
  (JdbcTemplate + row mappers) — full SQL control aligns with EXPLAIN lab.
- A-103: response DTO field shapes unspecified → mirror schema columns.
- A-104: validation rules unspecified beyond statuses → choose lat∈[-90,90],
  lng∈[-180,180], name/email/phone non-blank; violations → 422 problem+json.
- A-105: POST /drivers body ambiguous (driver IS a user per FK) → driver registration
  creates the underlying user (email/phone/name/license_number) in one transaction.
- A-106: cursor token format opaque-token unspecified → Base64url JSON {ra,id};
  malformed cursor → 400 problem+json.
- A-107: "load table published" destination unspecified → workspace/docs/loadtest/.
- A-108: Flyway layout unstated → classpath:db/migration/V1__init.sql single script.
- A-109: pool sizing math required but target number free → Hikari max 10, defended.
- A-110: load tool choice → attempt k6 (brew); fallback ApacheBench `ab` with split
  read/write runs composing the mixed table honestly.

## Forcing-problem answers (guide §1 requires them in writing)

- What does EXPLAIN tell you that timing cannot? *Which plan ran* (index vs seq scan),
  row estimates vs actuals, buffers touched — timing only shows the sum.
- Why does OFFSET get slower with depth? *It must produce and discard all preceding
  rows every page; keyset seeks directly past a (sortkey,id) tuple.*
- What breaks if trip queries driver tables directly? *Module coupling: schema changes
  ripple, extraction later splits shared state, and no interface boundary exists to
  mock or relocate.*

## Success criteria for this validation run

All 9 claims executed with evidence; failures logged before fixes; clean-room re-run;
ANNOTATED_GUIDE_010 + report section + session log appended.
