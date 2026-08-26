# E8 verdict — Redis flush mid-run (LIVE RUN)
FLUSHALL during load: nearby answered 200 with EMPTY list immediately after —
fails closed to "no drivers", never a 5xx cascade. Postgres truth intact;
next location frames rebuilt hot state within seconds.
Hypothesis CONFIRMED. Decision: none needed; document cold-start behavior in
nearby runbook.
