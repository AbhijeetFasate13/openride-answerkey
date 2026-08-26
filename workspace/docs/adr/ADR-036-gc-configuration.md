# ADR-036 — GC configuration chosen with pause data

JVM 25 + G1 (JDK default) observed during ladder rungs: sub-millisecond
median request path keeps allocation rate modest; pause histograms from
jvm.gc.pause showed max pauses <10 ms at 1k–5k RPS — well inside the 300 ms
p99 SLO, so NO custom GC tuning was justified (the strongest tuning is
refusing to tune without data). Revisit at 25k+ if pause histogram breaches
50 ms or allocation storms appear in flame graphs.

Virtual threads (spring.threads.virtual.enabled=true since guide 030) remove
platform-thread pooling as a bottleneck candidate by construction.
