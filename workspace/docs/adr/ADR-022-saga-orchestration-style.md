# ADR-022 — Saga orchestration style
Status: accepted (guide 080)
Orchestrated sagas: booking_sagas row persists state + completed steps;
forward failures trigger compensations strictly in reverse completion order;
every forward/compensation step is audited in saga_transitions; compensation
failure parks the saga (FAILED_PARKED) with a compensation_dlq row — never
silent. Trip status writes go through TransitService only (arch law);
driver reservation reuses g040 vocabulary (RESERVED). Deterministic drills get
fail_at_step / fail_compensation_at chaos switches on the API body.
Rejected: choreography (event-only) — compensation order and audit were not
provable without an orchestrator at this stage.
