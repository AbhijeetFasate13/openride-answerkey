# Guide 080 — Payments, Ledger & Settlement

> **Status:** ready
> **Est. effort:** 35–40 hours (the flagship — take it slow)
> **Prerequisites:** guides 050, 070

---

## 1. Goal & the forcing problem

**Goal:** the money spine: payment state machine, misbehaving PSP adapters,
double-entry ledger, idempotent payments, signed webhooks, a booking saga with
compensation, settlement batches, and a reconciliation engine that catches every lie
the outside world tells.

**The forcing problem — distributed systems' final boss:** money must remain correct
while **every component fails independently**: PSPs time out *after* charging, retry
messages duplicate, webhooks arrive late and twice, settlement files disagree with
your DB, and compensation itself can fail. Unlike a lost notification, a lost rupee
is an incident with your name on it. Concretely:

1. Retry `charge ₹500` after a network timeout → customer charged ₹1000 (M-2 broken)
2. `CAPTURED` payment receives a stale `PaymentFailed` webhook → state corrupted (E-2)
3. Ledger says merchant earned ₹1000; bank file says ₹980 → who is lying? About what?
4. Saga step 3 of 4 fails → steps 1–2 already committed → rollback is impossible;
   only *compensation* exists — and compensations can fail too.

**Before you build, answer in writing:**
- Why are balances derived from entries rather than stored and incremented?
- What does "idempotent" mean for an operation whose first attempt MAY have succeeded
  but you'll never know?
- Why is compensation not rollback?

## 2. Research topics

Start from [`references/08-payments-ledger.md`](../references/08-payments-ledger.md),
[`references/09-resilience-patterns.md`](../references/09-resilience-patterns.md):

- Stripe's idempotency design — *key storage, request hashing, concurrent keys*
- Double-entry accounting for engineers — *debits/credits as signed entries; zero-sum*
- Ledger schema debates — *immutable entries vs mutable balances; account types*
- Webhook signing & verification — *HMAC over timestamp+body; replay windows*
- Saga orchestration — *state machines driving steps; compensation tables*
- Settlement & reconciliation — *file formats, match classes, break handling*

## 3. Contracts (fixed)

### Payment state machine (same enforcement law as guide 050)

```
CREATED       → PROCESSING | FAILED
PROCESSING    → AUTHORIZED | FAILED
AUTHORIZED    → CAPTURED | CAPTURE_FAILED
CAPTURE_FAILED→ CAPTURED | FAILED        (retryable)
CAPTURED      → SETTLED | REFUND_PENDING
REFUND_PENDING→ REFUNDED
FAILED        → (terminal)   REFUNDED → (terminal)   SETTLED → REFUND_PENDING allowed
```

### APIs (all idempotent via Idempotency-Key)

```
POST /api/v1/payments                 {trip_id, amount_minor>0}      → 201 {payment_id, status}
POST /api/v1/payments/{id}/authorize  → 200 {status: AUTHORIZED|FAILED}
POST /api/v1/payments/{id}/capture    → 200 {status: CAPTURED|...}
POST /api/v1/payments/{id}/refund     {amount_minor≤captured}        → 202 {status: REFUND_PENDING}
GET  /api/v1/payments/{id}            → {status, ledger_txn_ids[], attempts[]}
POST /api/v1/bookings                 {rider_id, pickup, dropoff}    → saga entry point
```

### PSP adapter interface + mock providers

```java
interface PaymentAdapter {
  AuthResult authorize(Payment p);   CaptureResult capture(Payment p);
  RefundResult refund(Payment p, long amountMinor);
}
```

Three mocks behind config (`psp.mock.profile`):

| Profile | Behaviors |
|---|---|
| `reliable` | always succeeds, 50ms latency |
| `flaky` | configurable %: timeouts (no answer — charge MAY have happened), duplicate responses, unknown-state errors, random 5xx |
| `slow` | 2–30s latency (for resilience work in 085) |

Every mock logs its true outcome to a side-file — the "PSP truth" reconciliation needs.

### Double-entry ledger

```sql
ledger_accounts  (id UUID PK, name VARCHAR UNIQUE NOT NULL, type VARCHAR CHECK IN
                  ('ASSET','LIABILITY','REVENUE','EXPENSE'), currency CHAR(3))
ledger_entries   (id UUID PK, txn_id UUID NOT NULL, account_id UUID NOT NULL
                  REFERENCES ledger_accounts(id), direction CHAR(1) CHECK IN ('D','C'),
                  amount_minor BIGINT CHECK (amount_minor > 0), currency CHAR(3) NOT NULL,
                  created_at TIMESTAMPTZ DEFAULT now())
ledger_transactions (id UUID PK, reference VARCHAR UNIQUE NOT NULL,  -- e.g. pay_123:capture
                     created_at TIMESTAMPTZ DEFAULT now())
```

- Entries immutable (no UPDATE/DELETE — enforce via trigger or revoke)
- Every transaction zero-sum: `sum(D) = sum(C)` per `txn_id` — enforced in-tx by
  constraint-check query AND proven continuously by recon job (M-1)
- Canonical flows (implement exactly):
  - Capture ₹500 (fee 20, tax 3.60→360 minor): DR `psp_clearing` 50000 /
    CR `driver_payable` 47640? NO — use contract numbers below.
  
  **Canonical capture (₹500 fare = 50000 minor, platform fee ₹75 = 7500, driver gets ₹425 = 42500):**
  ```
  DR psp_clearing    50000
  CR driver_payable  42500
  CR platform_revenue 7500
  ```
  **Refund of ₹200 (20000):**
  ```
  DR platform_revenue 3000 · DR driver_payable 17000
  CR refund_clearing  20000
  ```

### Outbound webhooks (merchant notification)

- Payload: envelope per guide 060 + signature headers:
  `X-OpenRide-Signature: hex(hmac_sha256(secret, timestamp + "." + body))`,
  `X-OpenRide-Timestamp` — receivers reject skew > 5 min
- Retry schedule: 0s, 1m, 5m, 30m, 2h, 6h, 24h → then DLQ (rich payload: event_id,
  attempt_count, last_error, endpoint, correlation ids)
- DLQ console endpoints: list / inspect / replay

### Booking saga (orchestrated)

```
1. reserve driver (guide 040 machinery)      compensate: release reservation
2. authorize payment                          compensate: void/none needed
3. confirm trip (transition DRIVER_ASSIGNED)  compensate: cancel trip
Any failure ⇒ run compensations in reverse order; log saga state machine transitions.
Compensation failure ⇒ park in compensation-DLQ + alert (never silent).
```

### Settlement & reconciliation

- Settlement batch job: group CAPTURED payments/day → fees/tax breakdown → batch rows
- Recon engine ingests two external files (mock generators provided by seeder):
  PSP report + bank statement → match against internal by reference → classify:
  `MATCHED | MISSING_INTERNAL | MISSING_EXTERNAL | AMOUNT_MISMATCH | STATUS_MISMATCH`
  → breaks table with drill-down API
- All amounts BIGINT minor units; currency fixed INR

## 4. Build tasks

1. Payment FSM via guide 050's `transit()` machinery + audit trail.
   *Check:* property test over payment action sequences — legality holds (T-2 family).
2. Adapter interface + three mock profiles + PSP-truth side-log.
   *Check:* profile behaviors unit-tested deterministically.
3. Authorize/capture/refund endpoints w/ idempotency + attempt history.
   *Check:* timeout-during-capture drill: retry with same key → one capture effect
   (adapter dedup by idempotency key forwarded to "PSP").
4. Ledger tables + immutability + zero-sum enforcement + canonical flows above.
   *Check:* post-capture balance math test; tamper-attempt rejected.
5. Wire capture/settle/refund to ledger writes in same tx as state transition.
6. Webhook sender: signing, schedule, DLQ, replay CLI + fake merchant receiver
   (configurable 200/500/timeout/duplicate-delivery behavior).
   *Check:* receiver 500-ing → retries walk full schedule → DLQ row rich enough to
   debug without other systems.
7. Booking saga orchestrator + compensation execution + compensation-DLQ.
   *Check:* fail at each step (4 scenarios) — compensations fire reverse order;
   compensation-failure scenario parks + alerts visibly.
8. Settlement batch job + fee/tax math (integer-only).
9. Recon engine + mismatch file generators (seed honest files AND files containing:
   missing internal, missing external, amount off by 2000 minor, status conflict).
   *Check:* every seeded lie detected into the correct class; MATCHED flow clean.
10. **Money chaos campaign:** fault injector kills processes at every boundary while
    flaky-PSP profile runs a 5k-payment load → afterwards: M-1/M-2/M-3 hold (prove
    via recon + ledger zero-sum + idempotency replay), all seeded lies caught.

**Out of scope:** real PSP integrations, partial refunds, multi-currency, payout
scheduling, fraud scoring (ML later).

## 5. Acceptance gates

- [ ] **M-1 proven:** ledger zero-sum holds mid-load under chaos campaign
      (continuous checker green throughout)
- [ ] **M-2 proven:** concurrent duplicate captures (N=100) → exactly one capture
      effect; ledger shows one txn
- [ ] **M-3 proven:** timeout-retry drill across ALL money endpoints — original
      results returned verbatim, single effects
- [ ] Stale-webhook drill: `failed` after `captured` → classified IGNORED (E-2 reuse)
- [ ] Webhook drill: full retry schedule observed → DLQ payload sufficient for
      solo debugging → replay succeeds
- [ ] Saga drills: 4 failure points + compensation-failure parking, all documented
- [ ] Recon drill: 4 seeded lies → 4 correct classifications + 1 clean MATCHED run
- [ ] Chaos campaign report published (kills, outcomes, invariant proofs)
- [ ] ADRs: *ledger schema & immutability*, *saga orchestration style*, *webhook
      signing scheme*, *idempotency forwarding to PSP*

## 6. AI guardrails

**Permitted:** "Review my ledger insert path for zero-sum violations under
concurrency" · "Here's my saga state machine — which crash windows remain?" ·
"Interrogate my recon matching key choice."
**Banned:** "Implement the ledger" · "Write the saga" · "Generate the webhook signer."

## 7. Exit checklist

- [ ] All gates checked; M-1/M-2/M-3 marked ACTIVE with proof links
- [ ] Chaos campaign report committed under PR description
- [ ] ADRs filed
- [ ] Journal: draw the money-flow diagram from memory — every account, every arrow
- [ ] Compared with `main`
