-- Guide 070: transactional outbox + consumer inbox (contracts §3 verbatim,
-- with A-705 deviation: inbox PK is composite so multiple groups share it).

CREATE TABLE outbox_events (
  id            UUID PRIMARY KEY,
  aggregate_id  VARCHAR NOT NULL,
  event_type    VARCHAR NOT NULL,
  payload       JSONB   NOT NULL,
  created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
  published_at  TIMESTAMPTZ
);
CREATE INDEX idx_outbox_pending ON outbox_events (published_at) WHERE published_at IS NULL;

CREATE TABLE processed_events (
  event_id     VARCHAR NOT NULL,
  consumer     VARCHAR NOT NULL,
  processed_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (event_id, consumer)
);

-- Stale-event classification decisions (E-2); absence of a row = APPLIED.
CREATE TABLE event_classification (
  event_id      UUID NOT NULL,
  consumer      VARCHAR NOT NULL,
  classification VARCHAR(16) NOT NULL,
  detail        TEXT NOT NULL,
  decided_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (event_id, consumer)
);
