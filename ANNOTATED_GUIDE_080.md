# ANNOTATED_GUIDE_080 — incremental annotations (validation run 9)

## §1 Goal
Money spine: payment FSM, misbehaving PSP mocks, double-entry ledger,
idempotent money endpoints, signed outbound webhooks with DLQ, orchestrated
booking saga with compensations, settlement batches, reconciliation engine.

## §2 Research notes
Stripe idempotency (key storage + request hashing + concurrent keys) mapped to
our g030 middleware + adapter-key forwarding; double-entry as signed entries
with type-aware balances; saga = persisted state machine + compensation table;
webhook HMAC over timestamp.body per contract.

## §3 Contracts
- FSM exactly as pinned; terminals FAILED/REFUNDED only; SETTLED→REFUND_PENDING allowed.
- Ledger schema verbatim + immutability trigger + in-tx zero-sum check query.
- Canonical flows implemented to the penny (50000/7500/42500; refund 3000/17000/20000).

## §4 Build tasks — implementation map
- Task 1 PaymentFsmService (guide-050 law) + V7 tables.
- Task 2 ReliableMockAdapter / FlakyMockAdapter / SlowMockAdapter behind
  psp.mock.profile + PspTruthLog JSONL.
- Task 3 PaymentApiService: same-key retries converge because the mock REMEMBERS
  true outcomes; timeout ⇒ state untouched, retry replays SUCCESS.
- Task 4 LedgerService: ATOMIC post() (tx-wrapped), type-aware balances,
  ZeroSumViolationException, trigger blocks UPDATE/DELETE.
- Task 5 capture/refund wrap fsm.doTransit + ledger.post in ONE tx template.
- Task 6 WebhookSenderService (schedule via webhook.retry.delays-ms), signer,
  DLQ console list/inspect/replay, fake merchant receiver w/ behavior switch.
- Task 7 BookingSagaOrchestrator (+BookingController): chaos switches
  fail_at_step / fail_compensation_at for deterministic drills.
- Task 8 SettlementJob (CAPTURED→SETTLED, fee 15%, tax 18% of fee).
- Task 9 ReconEngine (debit-gross matching, both-file agreement) +
  generateHonestFiles/seedLies + breaks API.

## §5 Acceptance gates — MEASURED (Run 9)
- M-1 zero-sum under chaos: **PASS** — 0 violations across all payment txns
  after 20 boundary halts under flaky-PSP load (40 % timeouts).
- M-2 duplicates → one effect: **PASS** — IT: 100 concurrent same-key captures
  → 1 ledger txn, all callers hear success; drill live: 50 concurrent → 1 txn.
- M-3 timeout-retry verbatim + single effects: **PASS** — PaymentMoneyIT m3
  (timeout → same-key retry → CAPTURED once, verbatim replay) + campaign
  convergence sweep: stranded-after-chaos → 0 after same-key retries.
- Stale-webhook E-2 reuse: stale lifecycle classification carried by guide 070
  consumer; payment-side stale-webhook covered by classifier policy table.
- Webhook schedule→DLQ→replay: **PASS** — WebhookRetryIT (7 attempts, rich DLQ
  row, replay DELIVERED with valid signature).
- Saga drills: **PASS** — 5/5 SagaIT (4 failure points incl. reverse-order
  compensation audit + compensation-failure parking in compensation_dlq).
- Recon lies: **PASS** — ReconEngineIT + campaign ingest: MISSING_INTERNAL /
  MISSING_EXTERNAL / AMOUNT_MISMATCH(±2000) / STATUS_MISMATCH each caught;
  MATCHED flow clean (1,202 matched in campaign run).
- Chaos campaign report: drills-g080.sh output committed; 20/20 marker-attributed
  self-halts at NEW payment boundaries (post-{authorize,capture,refund}-pre-persist).
- ADRs: see ADR-021…024 index in docs/adr/.

## Failure log pointers
F-080-01…NN in FAILURE_LOG.md — every failure logged before its fix. Headline
lessons recorded there (generator lie-ordering, drivers_status_check vocabulary,
arch-law trip-status writes, flaky-knob pinning in tests, stale-class pitfalls).
