# ADR-023 — Webhook signing scheme
Status: accepted (guide 080)
X-OpenRide-Signature = hex(HMAC-SHA256(secret, timestamp + "." + body)),
X-OpenRide-Timestamp = epoch seconds; receivers reject |skew| > 5 min (replay
window). Schedule 0s/1m/5m/30m/2h/6h/24h then DLQ with rich payload
(event_id, attempt_count, last_error, endpoint); console list/inspect/replay.
Retry delays configurable in ms for deterministic tests.
Rejected: JWT-based payloads (heavier, no receiver-side simplicity win);
signature-over-body-only (replayable).
