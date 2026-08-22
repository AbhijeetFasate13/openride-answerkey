# ADR 002 — Separate liveness vs readiness probes

- **Status:** accepted (backfilled from Guide 000 exit checklist)
- **Date:** 2026-08-22

## What failure forced this?

During the Stage-0 failure drill, PostgreSQL was stopped while the app kept serving.
A single combined health endpoint would have reported "unhealthy", and Kubernetes
would have **restarted a perfectly healthy process** — losing warm caches and in-flight
work to fix a dependency problem the restart cannot fix. Conversely, a readiness-only
world cannot tell "dependency down" from "process wedged".

## Decision

`/healthz` = liveness: answers only *is this process alive*, never touches dependencies.
`/readyz` = readiness: probes PostgreSQL (`SELECT 1`, 2s timeout); 503 when down.

## Alternatives considered

| Alternative | Why rejected |
|---|---|
| One combined `/health` | Restart storms on dependency outages (the drill) |
| Readiness cached for N seconds | Stale positives; defeats the probe's purpose |

## Consequences

- Dependency outages remove pods from load-balancing without restarts (proven:
  readyz 503 ↔ DB lifecycle; healthz stayed 200 throughout).
- Every new dependency must decide which probe (if any) it may fail — documented per
  stage.
