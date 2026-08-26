# ADR-025 — Client-side timeouts with deadline propagation

Reproduced failure: slow-PSP captures at 2–30 s latency blocked callers for the
full mock window (evidence cascade_failfast.csv: 3.1 s waits before any bound).

Pattern: every outbound hop runs on a bulkhead worker under
min(opBudget, remaining parent deadline); expiry cancels WITH interrupt and
fails retryable. Edge mints now+10s budget absent X-Request-Deadline.

Parameters: authorize 3000 / capture 5000 / refund 5000 ms; nearby 800 ms.

New failure accepted: cancelled work may still complete remotely; the orphaned
outcome surfaces on same-key retry via idempotency memory (guide 080), never
as a second ledger effect (ResilienceMoneyIT m85a).
