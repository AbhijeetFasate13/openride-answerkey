# ADR-017 — Dual-write gap deferred to guide 070 (accepted-for-now)

- **Status:** accepted
- **Date:** 2026-08-24
- **Deciders:** validation run 7 (guide 060)

## What failure forced this?

The guide's exit checklist demands the known gap be named with its EXACT
failure window. Publishing happens AFTER the DB transaction commits (intent
execution), so a crash or broker outage in that window loses the event —
the trip state says one thing, the event log never learns.

## Context — exact failure windows

1. **Post-commit, pre-publish crash** (`IntentExecutor.executeOne` between
   `claim()` and `performEffect`): intent_effects row already inserted → on
   recovery `claim()` returns false → effect NEVER re-executed. Event lost.
   Window ≈ milliseconds per intent, but EVERY kill -9 after commit before
   publish lands here.
2. **Publish fails transiently** (broker down / timeout): claim is spent,
   publisher throws IllegalStateException, executor swallows and marks done.
   Event lost even though the system stays up.
3. **Recovery-time publish failure** (`FsmStartupRecovery` re-drives pending
   intents at boot): same as 2 — no retry/backoff; WARN logged only.

What MITIGATES but does not close it: pending_intents are durable IN the same
DB transaction as the transition (no "committed row without any trace"
state), so the gap is bounded to effects whose claim fired — not silent
divergence of the state machine itself.

## Decision

Accept windows 1–3 until guide 070's transactional outbox replaces
post-commit intents with atomic write-to-outbox + relay. Documented here and
in code comments (`publishTripEvent`, `EventPublisher`).

## Alternatives considered

| Alternative | Why rejected | What would change our mind |
|---|---|---|
| publish inside DB tx | Kafka send cannot join a JDBC tx; rollback divergence worse | none |
| retry w/ backoff on publish failure | converts loss into delay only if process survives; adds ordering hazards | if window 2 dominates incident stats pre-070 |
| implement outbox NOW | out of guide-060 scope by contract | never unilaterally |

## Tradeoffs accepted

At-least-once delivery is NOT yet end-to-end guaranteed: consumers dedup
(event_id) but producers can still lose events entirely. Replay tooling can
recover ONLY events that actually reached the log.
