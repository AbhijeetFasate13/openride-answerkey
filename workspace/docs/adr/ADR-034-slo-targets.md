# ADR-034 — SLO targets (PROVISIONAL pending guide-110 data)

Availability 99.9% / API p99 300ms / location ingest 100ms / match assign 2s /
payment success 99.5% / analytics freshness 60s.

All six PROVISIONAL until guide 110's load ladder yields capacity curves;
chosen from contract defaults plus measured headroom in runs 8–11 (freshness
p99 0.22s vs 60s ⇒ generous). Burn windows: SRE workbook defaults
(14.4×/1h page, 6×/6h page, 3×/24h ticket).
