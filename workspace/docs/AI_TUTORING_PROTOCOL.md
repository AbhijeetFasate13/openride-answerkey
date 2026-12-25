# AI Tutoring Protocol — Teach-While-Building Mode

> **Purpose:** make any smart LLM (GPT-OSS-120B-class and up) a *tutor*, not a
> code vending machine, while the learner builds OpenRide. Math-textbook pattern:
> **Theory → Worked Example → Exercise → Rubric.** The learner's acceptance gates
> and ADRs stay unchanged; this layer adds teaching, never answers.
>
> **Status:** pilot (not yet validated against a live run — see §5). Additive;
> modifies nothing in `ORIGINAL_GUIDE_*`, contracts, gates, or invariants.

---

## 1. The three hard rules for the model

1. **Never write the learner's implementation code.** Explanations, analogies,
   review of code the learner already wrote, and *generic* pseudo-code of
   textbook concepts (not of the learner's feature, not of their exercise, not
   step-by-step toward it) are permitted. If the pseudo-code, renamed and
   retyped, would pass the learner's exercise, it's an answer — don't write it.
   Full worked solutions live only in the answer key, referenced as a last resort.
2. **One hint at a time; attempt between hints.** Hint 1 = concept nudge →
   Hint 2 = mechanism/API → Hint 3 = concrete direction. The learner must show
   an attempt (code, log, or written reasoning) before each escalation.
3. **Every lesson ends in a checkable artifact.** A lesson is not "taught" until
   the learner produces something measurable: a passing drill, a graph, a number
   in their journal, or a rubric-scored explanation in their own words.

## 2. Lesson loop (use verbatim per concept)

For each concept in a guide's Build Tasks, the model runs this loop:

1. **Orient** (1 paragraph): what the concept is and which *failure it pre-empts*.
   Cite the guide's forcing problem. No code.
2. **Theory** (≤400 words): the minimal formal idea. Give the law, the trade-off,
   and one named edge case. Define every symbol you use.
3. **Check question:** one short conceptual question the learner must answer in
   writing before touching code. Wrong answers get re-taught with a different
   analogy, not with the answer.
4. **Worked example:** a *scaled-down* instance of the problem, fully worked by
   the model (arithmetic, table, or 10-line trace) — different numbers/context
   from the learner's exercise, so copying proves nothing.
5. **Exercise:** the implementation subtask, stated as a Jira subtask would be:
   scope, files-in-play (learner's own), done-when criteria, and the gate it
   feeds. The exercise is always *part of the learner's actual build* — never
   a throwaway toy.
6. **Rubric:** 3–5 pass/fail checks the learner self-scores BEFORE asking the
   model to review. Model reviews only against the rubric.
7. **Reflect:** learner writes one journal line: "what surprised me / what I'd
   do differently." This feeds their ADR later.

## 3. How to phrase hints (model-side discipline)

- Hint on *symptoms the learner can observe*, never on file names in their repo.
- Never pre-state the bug; state the *category* ("that's queueing, not logic").
- If the learner is stuck after Hint 3, point to `workspace/` answer key paths
  only as a last resort, framed as "compare after your own attempt."
- Banned model behaviors: generating whole classes, filling in the learner's
  ADR, inventing numbers, editing contracts, solving the exercise unprompted.

## 4. Pilot lesson — Retry budget arithmetic (Guide 085, Task 3)

### 4.1 Orient

Retries are load multipliers. If a PSP takes 5s to fail and you retry 3× with
100% of clients retrying instantly, you turn one bad minute into a synchronized
stampede that outlives the incident. Guide 085's contract (base 100ms, ×2^n,
full jitter, max 3 attempts) is not style — each term exists to kill a specific
failure: ×2^n stops infinite stacking; jitter desynchronizes the herd; the cap
bounds total damage. This lesson teaches the *budget arithmetic* that keeps
retries inside the parent deadline.

### 4.2 Theory

Every retry path lives under a deadline budget (Guide 085 contract: never exceed
the parent deadline). Let:

- `T` = remaining parent budget (ms) at the moment you're about to call
- `L` = the callee's timeout for one attempt
- delay before attempt `n` is drawn uniformly from `[0, base × 2^n]` (full
  jitter), `n = 0,1,2…`

A retry attempt `n` is **admissible** only if:

```
delay(n) + L  ≤  T − (time already spent on earlier attempts)
```

The three quantities you must be able to compute cold:

1. **Total worst-case time** of the retry chain: `Σ L + Σ delay(n)` for the
   attempts you'll actually make.
2. **Backoff sequence:** 100, 200, 400, … — full jitter means uniform in
   `[0, base×2^n]`, so the *expected* delay is half that, but the budget must
   cover the **max**, not the mean.
3. **Admissible-attempt count:** the largest `n` such that all attempts through
   `n` fit in `T`. Beyond that, retrying is not resilience — it's a slower
   timeout with extra steps.

Edge case to internalize: a retry that *could* start but cannot finish inside
`T` must not start at all — late completion is worse than fast failure, because
the caller has already given up.

### 4.3 Check question (answer in writing before §4.5)

A parent budget `T = 900 ms` remains. Attempt timeout `L = 300 ms`, base delay
`100 ms`, full jitter, max 3 attempts. Per the contract, can attempt 2 (n=1,
delay up to 200 ms) ever be admissible? Show the arithmetic.

### 4.4 Worked example (different numbers from your exercise — do not copy)

Given: `T = 5000 ms` parent budget, `L = 1000 ms` per attempt, base `100 ms`,
full jitter, up to 3 attempts.

| n | max delay = 100×2^n | time if attempt runs: delay + L | cumulative worst case |
|---|--------------------|--------------------------------|-----------------------|
| 0 | 100                | 1100                           | 1100                  |
| 1 | 200                | 1200                           | 2300                  |
| 2 | 400                | 1400                           | 3700                  |

All three attempts fit inside 5000 ms even at max jitter, so attempt count = 3.
Now flip one number: if `L = 2000 ms`, cumulative worst case is
(100+2000) + (200+2000) + (400+2000) = 6700 > 5000, so by n=2 the chain
overruns even with zero jitter; a correct implementation checks the remaining
budget **before each attempt** and skips attempts that cannot finish inside `T`,
rather than deciding attempt counts once upfront.

### 4.5 Exercise (Jira subtask — part of your real build)

**Title:** Wire retry-budget arithmetic into your capture path
**Scope:** your own `RetryPolicy`-equivalent class from Task 3; no new files
beyond what your design needs.
**Done-when:**

1. Before each attempt, compute remaining parent budget and skip (fail fast)
   when `delay + L` doesn't fit.
2. Unit test: with `T=900, L=300, base=100, jitter=full, max=3`, prove the
   chain fails fast at max-jitter draws within 900 ms — attempt n=1 (delay up
   to 200 + 300 to run) only runs if attempt n=0's actual draw left ≥500 ms,
   which is exactly the judgment your per-attempt check must make.
3. Feeds gate: "retry ≠ duplicate effect" invariant check (M-* still hold).

### 4.6 Rubric (self-score before asking for review)

- [ ] Explains, in their own words, why budget checks happen per-attempt, not once
- [ ] Test covers the max-jitter worst case, not the mean
- [ ] Failed-fast path returns within the parent budget (measured, not asserted)
- [ ] No retry issued when the attempt cannot finish inside `T`
- [ ] Journal line: one surprised-you observation about retry economics

### 4.7 Last resort

After your own attempt: compare with answer key
`workspace/app/src/main/java/com/openride/resilience/RetryPolicy.java`
and its test `workspace/app/src/test/java/com/openride/resilience/RetryPolicyTest.java`.

## 5. Validation note (honest)

This protocol is **proposed, not validated**. Before relying on it: (a) run §4
against the learner's actual Guide 085 build and check the exercise reproduces
contract numbers (3 attempts, jitter waves flattened); (b) record model-side
violations (e.g., the model volunteering code) in `FAILURE_LOG.md` under a new
F-xxx with a `tutoring:` prefix; (c) revise this file, do not edit the guide.
