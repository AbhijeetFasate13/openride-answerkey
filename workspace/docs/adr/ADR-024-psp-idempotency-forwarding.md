# ADR-024 — Idempotency forwarding to PSP
Status: accepted (guide 080)
Our Idempotency-Key is forwarded (namespaced per operation) to the adapter;
mocks remember the FIRST true outcome per key and replay it verbatim —
including after timeouts, where an inquiry returns the completed charge's
receipt. Service-side: ledger txn reference embeds the same key
(pay_{id}:{op}:{key}) so a duplicate POST can never double-post; unique
reference collisions are translated into success-with-original-result.
Timeouts leave OUR state untouched (retryable edge CAPTURE_FAILED exists for
genuine rejects). This is the M-2/M-3 backbone.
