# Runbook — nearby/dispatch (from E8 + g110 ladder)
Empty nearby results: Redis geo cold or flushed — fails closed by design;
frames rebuild within ~60s freshness window. Check ingest queue drops metric.
503 bursts at edge = shedding (check resilience_shedding_inflight vs caps).
Do NOT raise caps without Little's Law math (λ×W vs cap).
