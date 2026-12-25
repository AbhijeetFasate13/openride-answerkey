# AI Tutoring Lessons — Guide 080 (Payments, Ledger & Settlement)

> Companion to [`AI_TUTORING_PROTOCOL.md`](AI_TUTORING_PROTOCOL.md). One lesson per
> Build-Task concept per Guide 080. The learner's contracts and gates are unchanged;
> lessons teach, exercises are parts of the learner's real build. Not yet validated
> against a live run (protocol §5).

**Lesson index** (guide task → lesson):
1. Double-entry zero-sum ledger (task 4) — §1
2. Idempotent capture with forwarded idempotency keys (task 3) — §2
3. Webhook signing, schedule & DLQ (task 6) — §3
4. Saga compensation (task 7) — §4
5. Recon classification (task 9) — §5
6. Integer-only settlement math (task 8) — §6

---

## §1 Double-entry zero-sum ledger (task 4)

### Orient

The ledger is the court of law for money. Guide 080's forcing problem: when PSP,
bank file, and your DB disagree, *something internal must be beyond dispute*. A
mutable `balances` table incremented here and there can't be that — one crashed
increment between two updates and every later number is fiction. Immutable
entries + zero-sum transactions give you a system where a single SQL query
proves integrity at any moment (invariant M-1).

### Theory

Two rules, both mandatory:

1. **Every money movement is a transaction of signed entries.** Debit (DR) and
   credit (CR) are recorded per account; the *same* transaction touches at
   least two accounts. Contract convention: DR to asset/expense accounts are
   positive, CR to liability/revenue accounts are positive — equivalently,
   per transaction, `sum(signed amounts) = 0` where DR contributes +amount to
   asset/expense accounts and −amount to liability/revenue accounts, and CR the
   reverse. (Sign conventions differ across ledger schools; the contract's
   zero-sum check defines yours — implement it one way, test it that way.)
2. **Entries are immutable.** Corrections are new reversing entries, never
   edits. Tamper-protection: DB trigger or revoked UPDATE/DELETE (contract
   requires the enforcement).

Why zero-sum catches real bugs, not just pedantry: if capture writes
`DR psp_clearing 50000 / CR driver_payable 42500 / CR platform_revenue 7500`
then `50000 − 42500 − 7500 = 0` — the books balance by construction. If a
developer later "optimizes" by writing only the driver credit (forgetting the
platform fee), the sum is −7500 and the transaction is *rejected before it can
corrupt anything*. Zero-sum turns "did we lose money?" from an investigation
into a `SELECT`.

Edge case: the zero-sum check must run **inside the same transaction** as the
entry inserts, atomically. A check after commit is a rumour; two processes
inserting concurrently under separate checks can both see a balanced world and
commit an unbalanced one (F-080-02's lesson: non-atomic `post()`).

### Check question (answer before §1.4)

Why is "store a balance column and increment it" structurally unable to give
you the court-of-law property, even if you're careful? Answer in terms of what
evidence survives a crash mid-write.

### Worked example (different numbers from your exercise — do not copy)

Refund of ₹120 (12000 minor) from a ₹500 capture where fee was ₹75 (7500) and
driver got ₹425 (42500). Refund proportion: 12000/50000 = 24%.

```
DR platform_revenue 1800   (7500 × 0.24)
DR driver_payable  10200   (42500 × 0.24)
CR refund_clearing 12000   (amount refunded)
sum: 1800 + 10200 − 12000 = 0  ✓
```

Note the two-step reasoning a correct implementation makes mechanically:
(1) each participating account's *signed* contribution, (2) the arithmetic sum
equals zero. Note also what's NOT here: no balance column was read or written —
balances are always `SELECT sum(...) FROM ledger_entries WHERE account_id=?`,
derived, never stored.

### Exercise (Jira subtask — part of your real build)

**Title:** Atomic zero-sum `post()` for capture entries
**Scope:** your own `LedgerService`-equivalent from task 4.
**Done-when:**

1. `post(txnId, entries)` writes all entries and checks
   `sum(signed) = 0` **in the same DB transaction**, rejecting with an
   exception on violation (no partial rows possible).
2. Unit test: a deliberately unbalanced entry set (drop the platform-fee leg
   from the canonical capture) is rejected and `SELECT count(*)` on entries for
   that txn is 0 afterwards.
3. Concurrency test: two threads posting the same txn_id — exactly one commits.
4. Feeds gate: M-1 (zero-sum proven mid-load under chaos, guide task 10).

### Rubric (self-score before asking for review)

- [ ] Explains why balance columns can't survive crash-mid-write unambiguously
- [ ] Zero-sum check and entry inserts share one transaction (verified by test 1)
- [ ] Unbalanced write attempt leaves zero rows (test 2)
- [ ] Concurrent same-txn posting yields exactly one commit (test 3)
- [ ] Journal line: what surprised you about "immutability as auditability"

### Last resort

After your own attempt: compare with answer key
`workspace/app/src/main/java/com/openride/ledger/LedgerService.java` and test
`workspace/app/src/test/java/com/openride/ledger/LedgerServiceTest.java`.

---

## §2 Idempotent capture: one key, one effect (task 3)

### Orient

Guide 080's forcing problem #1: retry `charge ₹500` after a network timeout →
customer charged ₹1000. The timeout is ambiguous — "no answer" and "did not
happen" are indistinguishable from your side. The fix is not avoiding retries
(it's guide 085's job to retry *well*) but making the operation's *effect* a
pure function of an idempotency key: same key, same effect, no matter how many
times or from how many threads it arrives (invariant M-2).

### Theory

An idempotency layer is a **claim check**:

1. Caller mints a key (UUID) per logical operation and sends it on every retry
   of *that logical operation* — not per HTTP attempt.
2. Server: look up key → hit? return the **stored original response verbatim**
   (M-3 requires "original results returned verbatim"); miss? insert claim row
   with the key (unique constraint = the arbitration), execute, store response.
3. The unique constraint is the whole trick: when 100 concurrent duplicates
   race, the DB grants the claim to exactly one insert; everyone else either
   waits for the stored response or gets the stored one. No check-then-act
   window survives a unique index.
4. Forward the key to the PSP too (contract: "adapter dedup by idempotency key
   forwarded to PSP") — your DB dedup and theirs compose into two independent
   nets.

Two failure classes to internalize:

- **Key per attempt** (new key each retry) = idempotency theater; the PSP sees
  N different logical charges.
- **Interleaving:** if you execute *then* record, a crash between them means
  the next attempt re-executes — the "MAY have succeeded but you'll never know"
  case from the guide's pre-questions. The claim row must be written in the
  same transaction as the effect, or the recovery path must be able to finish
  what was started (that's why CAPTURE_FAILED→CAPTURED exists in the FSM).

Edge case: claim rows must record the *response*, not just the fact — replaying
with a 200-with-no-body would still double-charge if the caller retries the
HTTP call without the key.

### Check question (answer before §2.4)

The claim row and the capture effect cannot share one DB transaction — the PSP
is an external system. Given that, where does the "crash between claim and
effect" risk actually live, and what single property of the claim row lets
recovery close it?

### Worked example (different numbers from your exercise — do not copy)

Two clients race to capture payment `pay_7` with the same idempotency key `K`:

```
t1: INSERT claim(K, status=PROCESSING)  → granted (rowcount 1)
t2: INSERT claim(K, ...)                → unique violation → not granted
t1: call PSP charge ₹750 (75000 minor)  → succeeds
t1: UPDATE claim SET response=200 body  → committed
t2 (polling): SELECT claim WHERE K      → response present → return it verbatim
```

Effect: one ₹750 charge. Ledger shows one txn. Now the crash case: t1 dies
after `INSERT claim` but before PSP returns. t2 polls: claim exists, response
absent → t2 does NOT re-execute blindly; the claim's recorded state ("in
flight, effect pending") drives a recovery: re-invoke PSP with the same key —
the *PSP's* dedup now answers whether the charge happened, and either way one
effect results. This is why the key must be forwarded, not just checked
locally.

### Exercise (Jira subtask — part of your real build)

**Title:** Idempotent capture endpoint with claim-row arbitration
**Scope:** your own capture endpoint + adapter call from task 3.
**Done-when:**

1. Capture with idempotency key: first call executes; replay with same key
   returns the stored response verbatim (assert byte-equal body).
2. Concurrency test: 100 threads capture with one key → exactly one PSP call
   (assert via PSP truth log), one ledger txn, 100 identical responses.
3. Timeout-during-capture drill from the guide: retry same key after simulated
   PSP timeout → single capture effect.
4. Feeds gates: M-2 (100-way duplicate → one effect), M-3 (verbatim replay).

### Rubric (self-score before asking for review)

- [ ] Explains why the key is per logical operation, not per HTTP attempt
- [ ] Unique-constraint arbitration proven under concurrency (test 2)
- [ ] Replay returns stored response verbatim (test 1)
- [ ] Can name where the crash window lives and what property closes it
- [ ] Journal line: what surprised you about claim-check economics

### Last resort

After your own attempt: compare with answer key
`workspace/app/src/main/java/com/openride/payment/api/PaymentApiService.java`
and `workspace/app/src/test/java/com/openride/payment/PaymentMoneyIT.java`.

---

## §3 Webhook signing, schedule & DLQ (task 6)

### Orient

Your system notifies merchants; merchants' receivers will be down, slow, or
lying. Three threats: a forged webhook (attacker), a replayed one (attacker
captured an old valid body), and a silently lost one (your side). Guide 080's
contract answers all three: HMAC over `timestamp + "." + body`, 5-minute skew
rejection, escalation schedule 0s→1m→5m→30m→2h→6h→24h, then DLQ with a rich
payload. The lesson: signing is identity, the schedule is patience, the DLQ is
dignity — a failed delivery must remain debuggable by one person alone.

### Theory

**HMAC verification, in order (skip order = vulnerabilities):**

1. Parse `X-OpenRide-Timestamp` → reject if `|now − ts| > 300s` (replay window).
2. Compute `hex(hmac_sha256(secret, ts + "." + rawBody))` — compare against
   `X-OpenRide-Signature` with a **constant-time comparison** (a naive
   `String.equals` leaks match-length through timing).
3. Only then parse/act on the body. Order matters: verify bytes, then parse.

**Retry schedule math:** escalation exists because transient outages have
heavy-tailed durations. 0s catches blips; minutes catch process restarts; hours
catch deploys. Six retries then DLQ = bounded total patience (~32h 36m worst
case) with an audit trail.

**DLQ payload contract:** `event_id, attempt_count, last_error, endpoint,
correlation ids` — the test is: given ONLY this row, can you decide what
happened and what to do? If you need to query three other systems, the payload
isn't rich enough (the guide's check: "DLQ row rich enough to debug without
other systems").

Edge case: duplicate delivery is normal, not exceptional — receivers must
dedup by `event_id`; your sender must tolerate a 200 that arrives after you've
already scheduled a retry.

### Check question (answer before §3.4)

Why must the timestamp be *inside* the signed payload rather than only in a
header? What attack does signing the body alone leave open?

### Worked example (different numbers from your exercise — do not copy)

Verification of a forged webhook (receiver side):

```
received: ts=1758000000, body={"event_id":"e1",...}
header sig: hex(hmac(K, "1758000000.body"))  = 9f2a…  (claimed)
compute:    hex(hmac(K, "1758000000" + "." + rawBody)) — must compare bytes
```

Now the schedule for a receiver that 500s forever (6 retries max, guide
contract): deliveries at t+0, t+1m, t+6m, t+36m, t+2h36m, t+8h36m, t+14h36m →
after the 7th delivery (24h delay after the 6th) → DLQ. Cumulative patience:
0+1+5+30+120+360+1440 = 1956 min ≈ 32h 36m of tolerance before giving up —
long enough to outlive a weekend outage starting Friday 17:00 (resumes Tuesday
09:00 = 64h > 32h36m → DLQ'd, visible, replayable — not silently lost).

### Exercise (Jira subtask — part of your real build)

**Title:** Signed webhook sender with escalation schedule + rich DLQ
**Scope:** your own sender from task 6 + fake merchant receiver.
**Done-when:**

1. Receiver gets `X-OpenRide-Signature` + `X-OpenRide-Timestamp`; a receiver
   test verifies tampered body → rejected, stale ts (6 min old) → rejected,
   valid body → accepted.
2. Receiver configured to always 500: observe the full schedule (compressed
   clock OK if deterministic) → DLQ row contains all five contracted fields →
   replay from DLQ succeeds once receiver flips healthy.
3. Duplicate-delivery tolerance: same event delivered twice → receiver's dedup
   (by event_id) processes effect once.
4. Feeds gate: webhook drill (schedule observed, DLQ debuggable solo, replay).

### Rubric (self-score before asking for review)

- [ ] Can explain why ts is inside the signature and skew is checked before parse
- [ ] Schedule is data (a list), not hardcoded sequential calls
- [ ] DLQ row passes the solo-debugging test for all five fields
- [ ] Receiver dedup proven by test
- [ ] Journal line: which of the three threats the schedule does NOT address

### Last resort

After your own attempt: compare with answer key
`workspace/app/src/main/java/com/openride/webhook/WebhookSigner.java`,
`workspace/app/src/main/java/com/openride/webhook/WebhookSenderService.java`,
and `workspace/app/src/test/java/com/openride/webhook/WebhookRetryIT.java`.

---

## §4 Saga compensation (task 7)

### Orient

Booking spans three systems: reserve driver (Redis/PG), authorize payment
(PSP), confirm trip (PG). Step 3 fails — steps 1–2 are already committed
elsewhere. There is no transaction spanning a PSP. Guide 080's contract:
compensations in reverse order, logged transitions, and compensation failure
parks in a DLQ with an alert — never silent. The lesson: a saga is a state
machine whose *only* job is to make "undo" executable when "rollback" doesn't
exist.

### Theory

1. **Compensation ≠ rollback.** Rollback restores a pre-transaction state
   nobody observed. Compensation executes a *new, forward* action that
   negates the effect (release reservation, void auth). It can fail — hence
   compensation-DLQ + alert, never silent retry-forever.
2. **Reverse order** is not convention: it's dependency order. Step 3 (confirm
   trip) may only exist because step 1 (reservation) held a driver; undoing 1
   before 3 would strand a trip confirmed against a freed driver.
3. The saga state machine must persist **every transition** (which step, which
   outcome) *before* executing the next step — after a crash mid-saga, recovery
   reads the journal and resumes/compensates from recorded state, not memory.
4. Idempotent compensations: a compensation may run after a partial success of
   itself (crash between "release sent" and "released recorded"), so release
   itself needs the same idempotency discipline as §2.

Edge case: "void/none needed" for authorize compensation (contract) is a
decision, not an omission — an auth hold that's never captured expires at the
PSP; compensating it eagerly is wasted calls and a new failure surface. Say
why in your ADR.

### Check question (answer before §4.4)

Your saga crashed after step 2 (authorize succeeded) but before recording the
step-2 completion. On restart, how does recovery decide whether to compensate
step 2, and what single design choice makes that decision possible?

### Worked example (different numbers from your exercise — do not copy)

A 2-step saga: S1 reserve inventory, S2 charge card. Failure injected during
S2. Ledger of transitions:

```
t0 START           → [log] SAGA_STARTED
t1 begin S1        → [log] S1_IN_FLIGHT
t2 S1 ok           → [log] S1_DONE
t3 begin S2        → [log] S2_IN_FLIGHT
t4 S2 FAILS        → recover: state = S2_IN_FLIGHT, S1 done
t5 compensate S1   → release inventory → SAGA_COMPENSATED (log each)
```

Crash variant: process dies between t3 and t4. Recovery reads last recorded
state (`S2_IN_FLIGHT`): the step's outcome is *unknown* — it might have
committed. Correct recovery re-queries the step's effect (or re-executes it
idempotently) before choosing compensate-forward. Recording intent *before*
acting (t3 before S2's call) is what makes t4's decision possible — the same
claim-check shape as §2.

### Exercise (Jira subtask — part of your real build)

**Title:** Booking saga orchestrator with recorded transitions + compensation
DLQ
**Scope:** your own orchestrator from task 7; three steps per guide contract.
**Done-when:**

1. All four failure-point drills fire compensations in reverse order (assert
   order from your own transition log).
2. Compensation-failure scenario parks in compensation-DLQ + alert fires —
   verified by drill, not by log statement existing.
3. Kill the process mid-saga (between any two steps) → recovery completes or
   compensates correctly from recorded state, never both-executes a step's
   effect twice.
4. Feeds gate: saga drills documented; ADR saga-orchestration-style filed.

### Rubric (self-score before asking for review)

- [ ] Explains compensation vs rollback in their own words, with a failure case
- [ ] Transition log written BEFORE each step executes (test kills process to prove)
- [ ] Reverse order justified by dependency, not convention (journal line)
- [ ] Compensation-DLQ parking observed in drill, alert fires
- [ ] Journal: which crash window worried you most and why

### Last resort

After your own attempt: compare with answer key
`workspace/app/src/main/java/com/openride/saga/BookingSagaOrchestrator.java`
and `workspace/app/src/test/java/com/openride/saga/SagaIT.java`.

---

## §5 Recon classification (task 9)

### Orient

Two external files (PSP report, bank statement) each tell a story about the
same money. Your ledger tells a third. Recon's job: decide, per reference,
which of `MATCHED | MISSING_INTERNAL | MISSING_EXTERNAL | AMOUNT_MISMATCH |
STATUS_MISMATCH` each line is — and never merge two different lies into one
wrong truth. The guide seeds four specific lies (missing internal, missing
external, amount off by 2000 minor, status conflict) precisely because each
tests a different matching rule.

### Theory

Recon is a **join with a preference order**:

1. Join key choice: `reference` (e.g. `pay_123:capture`) — unique per logical
   operation (contract) and present in both files. Amount alone can't be a key
   (two identical fares collide); timestamp alone can't (clock skew).
2. Classification precedence: for each reference, compare (a) presence in
   internal, (b) presence in external, (c) amounts, (d) statuses — *in that
   order*. A missing-internal line with a different amount is
   MISSING_INTERNAL, not AMOUNT_MISMATCH: the first divergence in the
   precedence chain names the class.
3. Unmatched ≠ error: MISSING_EXTERNAL for a refund still in flight is a
   timing artifact, not a lie — which is why the class taxonomy exists at all
   (each class has a different follow-up action).
4. Amount comparisons are integer-only (BIGINT minor units) — floats here
   would classify 1999.999999 vs 2000 as mismatch (or worse, not).

Edge case: one external line covering N internal ones (batch payout) — if the
mock generators never emit that, don't build for it yet; note it as future
work in the ADR (out of scope per guide).

### Check question (answer before §5.4)

Why does the precedence order matter? Give a concrete two-file example where
"report all mismatches" (no precedence) yields a *wrong* class name for the
underlying lie.

### Worked example (different numbers from your exercise — do not copy)

Three references, seeded file contents:

| reference | internal | external | correct class | why |
|---|---|---|---|---|
| ref_A | 12000 | (absent) | MISSING_EXTERNAL | internal truth, external silent |
| ref_B | (absent) | 34000 | MISSING_INTERNAL | external truth, internal silent |
| ref_C | 50000 | 52000 | AMOUNT_MISMATCH | both present, amounts differ (2000 off) |

Now the precedence trap: suppose ref_C's external file ALSO has status
`FAILED` vs internal `CAPTURED`. Naive "report everything" would emit two
breaks for ref_C (amount + status); with precedence, one class wins
(AMOUNT_MISMATCH — amounts compared before status), and the status difference
is *context inside the break row*, not a second class. One lie, one class,
one row — that's what makes break counts meaningful (guide's drill expects
4 lies → 4 correct classifications).

### Exercise (Jira subtask — part of your real build)

**Title:** Recon engine with precedence-based classification + break drill-down
**Scope:** your own engine from task 9 + the four seeded lie generators.
**Done-when:**

1. Clean files → 100% MATCHED, zero breaks (prove the happy path first).
2. Each of the four seeded lies lands in its correct class (assert class per
   reference, not just break count).
3. A deliberately double-lie line (amount AND status wrong) classifies once,
   by precedence, with the non-primary difference preserved as context.
4. Feeds gate: recon drill (4 lies → 4 correct classifications + clean run).

### Rubric (self-score before asking for review)

- [ ] Can justify the join key against amount/timestamp alternatives
- [ ] Precedence is explicit in code (a defined comparison order), not accidental
- [ ] Per-reference class assertions in tests (not just counts)
- [ ] Double-lie case handled once, by precedence
- [ ] Journal line: which class is "not a lie" and why the taxonomy still needs it

### Last resort

After your own attempt: compare with answer key
`workspace/app/src/main/java/com/openride/recon/ReconEngine.java` and
`workspace/app/src/test/java/com/openride/recon/ReconEngineIT.java`.

---

## §6 Integer-only settlement math (task 8)

### Orient

Settlement batches turn captured payments into payable rows: fees, tax,
net-to-driver — per day, per batch. The forcing problem: this is where floats
die. `0.01 + 0.02 ≠ 0.03` in IEEE754; a settlement file off by one minor unit
per payment across 50k payments is ₹500 of silent drift — and a recon break
storm the next morning. The guide's rule: amounts are BIGINT minor units,
math is integer-only, rounding happens exactly once at a contracted boundary.

### Theory

Three laws:

1. **All arithmetic in minor units (paise), BIGINT.** Floats are for
   physicists, not treasurers. ₹500 = 50000. A percentage is
   `(amount × pct) / 100` in integer math with a *contracted* rounding mode.
2. **Round once, at the contracted point.** Chained rounding (fee of fee, or
   rounding each line then summing) accumulates drift. Compute unrounded
   through the whole chain, round at the final contracted step.
3. **The split must be exact.** If fare 50000 splits fee 7500 + driver 42500,
   the implementation must *derive* one side as remainder: driver =
   50000 − 7500, never two independently rounded percentages that happen to
   sum right. The remainder-side-derivation law is what makes zero-sum
   structural rather than lucky (M-1 dependency).

Edge case: percentages that don't divide evenly (fee 7.5% of ₹333 = 24975 ×
0.075 = 1873.125) — the contracted rounding mode decides 1873 vs 1874; write
it down in the ADR, don't let `Math.round` decide by accident.

### Check question (answer before §6.4)

Why is `driver_amount = fare − fee` structurally safer than computing driver
amount independently with its own percentage? Answer in terms of what recon
would observe after 10,000 settlements.

### Worked example (different numbers from your exercise — do not copy)

Fare 61729 minor, platform fee 7.5%, GST 18% on the fee, round-half-up at each
contracted boundary:

```
fee_raw      = 61729 × 75 / 1000  = 4629.675  → fee = 4630        (half-up)
gst_raw      = 4630 × 18 / 100    = 833.4     → gst = 833          (half-up)
driver_net   = 61729 − 4630 − 833 = 56266     (derived, not computed)
zero-sum check: 4630 + 833 + 56266 = 61729  ✓
```

Note the order: fee and gst are the *contracted rounding points*; driver_net is
the remainder. Had we computed driver = fare × 92.5% independently and rounded,
we'd get 57099.325 → 57099, and 4630+833+57099 = 62562 ≠ 61729 — a ₹833
fabrication per row. Deriving the remainder is the whole game.

### Exercise (Jira subtask — part of your real build)

**Title:** Settlement batch job with exact split math
**Scope:** your own batch job from task 8.
**Done-when:**

1. Batch over the canonical capture numbers (₹500 fare = 50000 minor, fee
   ₹75 = 7500): driver 42500 derived as remainder, zero-sum verified.
2. A percentage case with a non-terminating product (e.g. 7.5% of 33333 — the
   guide's canonical capture numbers are a separate case) uses the contracted
   rounding mode, asserted in a unit test.
3. Sum over the batch: every row zero-sums; batch total equals sum of row
   totals (one reconciliation SELECT).
4. Feeds gate: recon MATCHED flow clean (task 9 depends on these numbers).

### Rubric (self-score before asking for review)

- [ ] Explains remainder-side derivation vs independent percentage math
- [ ] Rounding mode is explicit and contracted, not language-default
- [ ] No float/double anywhere in the money path (grep your own code)
- [ ] Batch reconciliation SELECT proves totals line up
- [ ] Journal line: the one place a float almost slipped into your code

### Last resort

After your own attempt: compare with answer key
`workspace/app/src/main/java/com/openride/settlement/SettlementJob.java`.
