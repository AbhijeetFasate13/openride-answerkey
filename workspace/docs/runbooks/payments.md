# Runbook — payments (from E2 + g080 campaign)
Symptoms: capture 503 storm → check breaker state gauge (resilience_breaker_state_psp).
If OPEN: PSP down — verify PSP truth log; expect auto-recovery probe ≤ open-ms.
If CLOSED but p95 capture >3s: PSP degraded — consider shedding P2 traffic.
Never: restart app to "fix" breaker; it re-opens state cleanly on recovery.
Escalate after 2 fast-burn pages.
