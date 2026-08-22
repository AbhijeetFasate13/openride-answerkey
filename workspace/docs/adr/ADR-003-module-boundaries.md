# ADR 003 — Module boundaries enforced by ArchUnit

- **Status:** accepted
- **Date:** 2026-08-22

## What failure forced this?

The trip feature needed rider existence checks. The path of least resistance is
injecting `UserRepository` directly — one import today, and by guide 060 "extract a
service" means untangling every such shortcut across four modules. Unenforced rules
decayed exactly this way in every legacy codebase any of us has inherited.

## Decision

Package layout `com.openride.{user,driver,trip}.{api,domain,infra}` + `common`.
Cross-module calls only via the other module's `api` package interfaces
(`UserQueries.register/existsById/findById`). Enforced by three symmetric ArchUnit
rules forbidding `.domain..`/`.infra..` reach-through, plus `common` independence.

## Alternatives considered

| Alternative | Why rejected |
|---|---|
| Convention-by-comment | Violations are invisible until extraction day |
| Separate Maven modules now | Premature: build complexity before boundaries are proven |
| Runtime-only DI discipline | Not testable; drifts silently |

## Tradeoffs accepted

- Facade interfaces add one indirection layer per cross-module call.
- ArchUnit adds ~1s to test runs.

## Consequences

- Extraction (guide 060+) becomes mechanical: api package = contract seed.
- Rule violations fail CI with the offending class named.
