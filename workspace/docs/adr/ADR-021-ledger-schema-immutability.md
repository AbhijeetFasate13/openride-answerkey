# ADR-021 — Ledger schema & immutability
Status: accepted (guide 080)
Entries are append-only rows keyed by txn; balances are DERIVED (type-aware
signed sums), never stored counters — derivation is auditable and race-free.
Immutability via BEFORE UPDATE/DELETE trigger raising an exception; zero-sum
enforced in-tx by a check query inside the posting transaction AND proven
continuously by reconciliation. Account-type sign convention: ASSET/EXPENSE
debit-positive, LIABILITY/REVENUE credit-positive. Canonical capture/refund
flows pinned to contract numbers (15% fee).
Consequences: corrections require compensating entries, never edits; storage
grows linearly (acceptable at our scale; partitioning later).
