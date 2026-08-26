# ADR-033 — Sampling: head error/slow/10% + collector tail-sampling

Head layer (SDK Sampler): every ERROR span kept; healthy at 10%. Guarantees
pager evidence never depends on a live collector. Tail layer (otelcol
tail_sampling): status_code=ERROR + latency>2s + probabilistic 10% — catches
slow-but-successful traces the head layer cannot see at decision time.

Cost accepted: tail buffering (5s decision_wait) delays visibility; kept
traces are a superset of either policy alone.
