# ADR 004 — Cursor (keyset) pagination with opaque Base64url tokens

- **Status:** accepted
- **Date:** 2026-08-22

## What failure forced this?

The contracted list endpoint must page through 50k+ rows. `OFFSET 1000` makes the
database *produce and discard* a thousand rows to return twenty — measured during
validation as flat-vs-degrading cost. Additionally, OFFSET pages shift whenever rows
are inserted mid-walk (duplicates/misses for clients).

## Decision

Keyset on `(requested_at DESC, id DESC)`; cursor = Base64url JSON
`[<Instant ISO-8601>, <id>]`; SQL predicate `(requested_at, id) < (?, ?)`; hard cap
`limit ≤ 100`; malformed cursor → 400 problem+json.

**Precision rule (learned the hard way — F-010-04):** token timestamps serialize as
ISO strings, never epoch-millis. Millis truncation silently skipped every
same-microsecond row in a bulk-seeded dataset.

## Alternatives considered

| Alternative | Why rejected |
|---|---|
| OFFSET | Linear cost growth; unstable under concurrent inserts |
| Sequential UUID page tokens | UUIDv4 has no time ordering; UUIDv7 later could simplify |
| Encrypted cursors | No threat model justifying it yet |

## Consequences

- Clients must treat tokens as opaque (contract note in API docs).
- Every list endpoint must declare its full sort key INCLUDING a unique tiebreaker.
- Measured: 10ms first page → 1ms at depth ~1000 (PaginationIT).
