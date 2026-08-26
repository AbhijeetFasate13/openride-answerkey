# ADR-045 — Cloud cost of truth (never run, priced anyway)

A truthful 100k-RPS campaign needs: ~8 load generators (c6i.2xlarge spot ≈
$0.15/h each), app nodes ~4× c6i.4xlarge, managed PG+Kafka+Redis ≈ $3–4/h,
total ≈$10–15/hour ⇒ a full contracted campaign (~8h) ≈ $100–150. What it
would change: real network latency/jitter between tiers, real multi-core SUT
headroom, and generator isolation — i.e., every number in this report would
stop being a lower bound.
