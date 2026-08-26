# ADR-037 — Load methodology

Open-loop constant-arrival-rate executors (k6) for all HTTP workloads —
closed-loop VU models hide exactly the saturation this guide exists to find.
Traffic mix contracted §3: 60% location frames (HTTP adapter into the same
ingest queue as WS, A-1103), 22% nearby reads, 10% full FSM journeys
(request→accept→arriving→at-pickup→start→complete), 5% payment mini-journeys
(create→authorize→capture on REAL trip ids), 3% illegal-transition cancels
(expected 4xx, excluded from error rates via explicit per-kind Rate metrics).

Durations compressed vs contract (A-1101); warmup excluded; hardware = single
laptop + Docker Desktop, documented here once. Seeded state: 500 real driver
rows flipped ONLINE within matching radius (synthetic ids silently no-op —
F-110 lesson), 200 seeded riders.
