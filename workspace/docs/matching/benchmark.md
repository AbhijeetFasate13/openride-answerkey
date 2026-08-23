# Guide 040 reservation benchmark (task 8)

100 concurrent virtual-thread riders; contention C× = riders-per-driver
ratio (C=1 → 100 drivers, C=10 → 10, C=100 → 1). Median of 5 measured
rounds after 2 warmups. p99 of individual reserve() call latency.
Service-level measurement (A-407); Hikari pool sized to eliminate
connection queueing (F-040-05).

| Strategy | Contention | reserves/s | p99 ms | winners |
|---|---|---|---|---|
| S1 | 1x | 10793 | 8.5 | 100 |
| S1 | 10x | 21603 | 4.2 | 10 |
| S1 | 100x | 16319 | 5.3 | 1 |
| S2 | 1x | 7432 | 13.1 | 100 |
| S2 | 10x | 4043 | 24.4 | 10 |
| S2 | 100x | 3362 | 29.4 | 1 |
| S3 | 1x | 8095 | 11.3 | 100 |
| S3 | 10x | 38745 | 2.4 | 10 |
| S3 | 100x | 54060 | 1.3 | 1 |
| S4 | 1x | 4865 | 20.2 | 100 |
| S4 | 10x | 5934 | 16.5 | 10 |
| S4 | 100x | 2750 | 35.9 | 1 |

## Reading the numbers

- **S3 (Redis lease)** dominates contended throughput (54k/s @100×) because the
  lease absorbs losers BEFORE Postgres is touched; cost = a second source of
  truth that can diverge (see divergence drill) + TTL management.
- **S1 (atomic CAS)** is the sweet spot at realistic dispatch rates: single
  statement, no extra infra, ≥16k/s even at 100×.
- **S2 (optimistic version)** degrades hardest under contention — every loser
  burns a read + failed write × bounded retries.
- **S4 (pessimistic FOR UPDATE)** pays row-lock queueing at 100× (~36ms p99)
  yet remains attractive when audit simplicity beats raw speed.
