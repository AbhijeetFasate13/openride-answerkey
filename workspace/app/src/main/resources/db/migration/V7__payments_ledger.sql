-- Guide 080: payments, double-entry ledger, sagas, webhooks, settlement, recon.

-- ============ payments core ============
CREATE TABLE payments (
  id               UUID PRIMARY KEY,
  trip_id          UUID,
  amount_minor     BIGINT      NOT NULL CHECK (amount_minor > 0),
  currency         CHAR(3)     NOT NULL DEFAULT 'INR',
  status           VARCHAR(24) NOT NULL DEFAULT 'CREATED',
  idempotency_key  VARCHAR(120) UNIQUE NOT NULL,
  captured_at      TIMESTAMPTZ,
  created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE payment_attempts (
  id           UUID PRIMARY KEY,
  payment_id   UUID NOT NULL REFERENCES payments(id),
  kind         VARCHAR(12) NOT NULL CHECK (kind IN ('AUTHORIZE','CAPTURE','REFUND')),
  profile      VARCHAR(16) NOT NULL,
  request_key  VARCHAR(120) NOT NULL,
  outcome      VARCHAR(24) NOT NULL,          -- SUCCESS|TIMEOUT|DUPLICATE|UNKNOWN_STATE|REJECTED_5XX
  psp_ref      VARCHAR(80),
  detail       VARCHAR(300),
  created_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_attempts_payment ON payment_attempts(payment_id);

CREATE TABLE payment_transitions (
  id         UUID PRIMARY KEY,
  payment_id UUID NOT NULL REFERENCES payments(id),
  from_status VARCHAR(24),
  to_status   VARCHAR(24) NOT NULL,
  actor       VARCHAR(24) NOT NULL,
  idempotency_key VARCHAR(120),
  occurred_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- ============ double-entry ledger ============
CREATE TABLE ledger_accounts (
  id       UUID PRIMARY KEY,
  name     VARCHAR(60) UNIQUE NOT NULL,
  type     VARCHAR(12) NOT NULL CHECK (type IN ('ASSET','LIABILITY','REVENUE','EXPENSE')),
  currency CHAR(3) NOT NULL DEFAULT 'INR'
);

CREATE TABLE ledger_transactions (
  id         UUID PRIMARY KEY,
  reference  VARCHAR(120) UNIQUE NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE ledger_entries (
  id         UUID PRIMARY KEY,
  txn_id     UUID NOT NULL REFERENCES ledger_transactions(id),
  account_id UUID NOT NULL REFERENCES ledger_accounts(id),
  direction  CHAR(1) NOT NULL CHECK (direction IN ('D','C')),
  amount_minor BIGINT NOT NULL CHECK (amount_minor > 0),
  currency   CHAR(3) NOT NULL DEFAULT 'INR',
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_entries_txn ON ledger_entries(txn_id);
CREATE INDEX idx_entries_account ON ledger_entries(account_id);

-- Immutability: entries are append-only forever.
CREATE OR REPLACE FUNCTION forbid_entry_mutation() RETURNS trigger AS $$
BEGIN
  RAISE EXCEPTION 'ledger_entries are immutable (% attempted)', TG_OP;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_entries_immutable
  BEFORE UPDATE OR DELETE ON ledger_entries
  FOR EACH ROW EXECUTE FUNCTION forbid_entry_mutation();

-- Canonical accounts (contract §3).
INSERT INTO ledger_accounts (id, name, type) VALUES
  (gen_random_uuid(), 'psp_clearing',    'ASSET'),
  (gen_random_uuid(), 'driver_payable',  'LIABILITY'),
  (gen_random_uuid(), 'platform_revenue','REVENUE'),
  (gen_random_uuid(), 'refund_clearing', 'LIABILITY');

-- ============ outbound webhooks ============
CREATE TABLE webhook_deliveries (
  id            UUID PRIMARY KEY,
  event_id      UUID NOT NULL,
  event_type    VARCHAR(48) NOT NULL,
  endpoint      VARCHAR(200) NOT NULL,
  payload       TEXT NOT NULL,
  attempt_count INT NOT NULL DEFAULT 0,
  last_error    TEXT,
  next_retry_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  status        VARCHAR(12) NOT NULL DEFAULT 'PENDING',  -- PENDING|DELIVERED|DLQ
  created_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_webhook_due ON webhook_deliveries(status, next_retry_at);

-- ============ booking saga ============
CREATE TABLE booking_sagas (
  id          UUID PRIMARY KEY,
  rider_id    UUID NOT NULL,
  pickup      VARCHAR(200) NOT NULL,
  dropoff     VARCHAR(200) NOT NULL,
  state       VARCHAR(24) NOT NULL DEFAULT 'RUNNING', -- RUNNING|COMPENSATING|COMPLETED|COMPENSATED|FAILED_PARKED
  completed_steps VARCHAR(24) ARRAY NOT NULL DEFAULT '{}',
  trip_id     UUID,
  payment_id  UUID,
  created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE saga_transitions (
  id         UUID PRIMARY KEY,
  saga_id    UUID NOT NULL REFERENCES booking_sagas(id),
  step       VARCHAR(32) NOT NULL,
  phase      VARCHAR(12) NOT NULL CHECK (phase IN ('FORWARD','COMPENSATE')),
  outcome    VARCHAR(12) NOT NULL,                    -- OK|FAILED
  detail     TEXT,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE compensation_dlq (
  id         UUID PRIMARY KEY,
  saga_id    UUID NOT NULL REFERENCES booking_sagas(id),
  step       VARCHAR(32) NOT NULL,
  error      TEXT NOT NULL,
  parked_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- ============ settlement & recon ============
CREATE TABLE settlement_batches (
  id            UUID PRIMARY KEY,
  batch_date    DATE UNIQUE NOT NULL,
  total_gross   BIGINT NOT NULL DEFAULT 0,
  total_fee     BIGINT NOT NULL DEFAULT 0,
  total_tax     BIGINT NOT NULL DEFAULT 0,
  payment_count INT NOT NULL DEFAULT 0,
  created_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE settlement_items (
  id         UUID PRIMARY KEY,
  batch_id   UUID NOT NULL REFERENCES settlement_batches(id),
  payment_id UUID NOT NULL REFERENCES payments(id),
  gross      BIGINT NOT NULL,
  fee        BIGINT NOT NULL,
  tax        BIGINT NOT NULL
);

CREATE TABLE recon_breaks (
  id               UUID PRIMARY KEY,
  source_file      VARCHAR(40)  NOT NULL,   -- PSP_REPORT | BANK_STATEMENT
  reference        VARCHAR(120) NOT NULL,
  classification   VARCHAR(24)  NOT NULL CHECK (classification IN
                     ('MATCHED','MISSING_INTERNAL','MISSING_EXTERNAL','AMOUNT_MISMATCH','STATUS_MISMATCH')),
  internal_amount  BIGINT,
  external_amount  BIGINT,
  detail           VARCHAR(300),
  created_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);
