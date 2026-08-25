# PROTOCOL_NOTES_080 — pre-registered ambiguities & decisions (before implementation)

- **A-801 FSM reading**: terminal states are FAILED and REFUNDED only; SETTLED is
  reachable FROM CAPTURED and may still go REFUND_PENDING (contract line 57).
  Unlisted edges = illegal, rejected via guide-050 transit() law.
- **A-802**: POST /payments creates payment in CREATED (201 {payment_id, status:"CREATED"}).
  amount_minor>0 enforced; INR only.
- **A-803 refund flow**: endpoint persists REFUND_PENDING, calls adapter, on success
  ALSO advances REFUNDED (legal edge) but responds 202 {"status":"REFUND_PENDING"}
  verbatim per contract.
- **A-804 fee math**: platform fee = 15% of amount (canonical: 50000→fee 7500,
  driver 42500). Integer minor units only; rounding = HALF-UP on fee.
- **A-805 refund split**: proportional at same rate (20000→DR revenue 3000,
  DR payable 17000, CR refund_clearing 20000) matching contract example.
- **A-806 PSP idempotency**: our Idempotency-Key forwarded to adapter; mocks dedup
  by key and replay the FIRST true outcome (basis of M-2/M-3).
- **A-807 PSP truth**: JSONL side-log (logs/psp-truth.jsonl) + every attempt row in
  payment_attempts. Recon consumes GENERATED report/bank files, not the side-log.
- **A-808 webhooks**: outbound merchant events payment.authorized/captured/
  capture_failed/failed/refunded; HMAC-SHA256 hex over "{timestamp}.{body}";
  skew window enforced receiver-side (5 min); schedule 0s/1m/5m/30m/2h/6h/24h→DLQ.
- **A-809 saga**: orchestrated, state persisted per booking (booking_sagas +
  saga_transitions audit); compensations run strictly reverse order;
  compensation failure ⇒ compensation_dlq row (never silent).
- **A-810 settlement**: daily batches over payments reaching CAPTURED (status in
  CAPTURED/SETTLED/REFUND_PENDING/REFUNDED with captured_at that day);
  breakdown gross/fee/tax where tax = 18% of fee, net_fee = fee − tax.
- **A-811 recon keys**: match on ledger txn reference (`pay_{id}:capture` style)
  against PSP report + bank statement references; classes per contract.
- **A-812 chaos campaign**: reuse fsi.* FaultInjector + NEW kill points at payment
  boundaries (post-authorize-pre-ledger, post-capture-pre-ledger,
  post-refund-pre-ledger); flaky profile under load; prove M-1/M-2/M-3 after.
- **A-813 webhook envelope**: guide-060 envelope shape reused as body; signature
  covers raw serialized body bytes.
- **A-814 adapters behind psp.mock.profile config; default reliable in prod yml;
  tests pick explicitly.**
