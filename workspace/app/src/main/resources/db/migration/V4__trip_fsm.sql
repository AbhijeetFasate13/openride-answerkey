-- Guide 050: trip FSM vocabulary supersedes the g040 minimal set (A-501).
-- Legacy ASSIGNED rows migrate to DRIVER_ASSIGNED so the invariant surface is clean.

ALTER TABLE trips DROP CONSTRAINT trips_status_check;

UPDATE trips SET status = 'DRIVER_ASSIGNED' WHERE status = 'ASSIGNED';

ALTER TABLE trips ADD CONSTRAINT trips_status_check CHECK (status IN (
  'REQUESTED', 'MATCHING', 'DRIVER_ASSIGNED', 'DRIVER_ARRIVING',
  'DRIVER_AT_PICKUP', 'TRIP_STARTED', 'TRIP_COMPLETED',
  'CANCELLED_RIDER', 'CANCELLED_DRIVER', 'EXPIRED'
));

CREATE TABLE trip_transitions (
  id BIGSERIAL PRIMARY KEY,
  trip_id UUID NOT NULL REFERENCES trips(id),
  from_status VARCHAR(16) NOT NULL,
  to_status VARCHAR(16) NOT NULL,
  actor VARCHAR(16) NOT NULL,
  idempotency_key VARCHAR(128) NOT NULL UNIQUE,
  occurred_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
-- plain index (F-010-08: no CONCURRENTLY in boot-time migrations)
CREATE INDEX idx_trip_transitions_trip ON trip_transitions (trip_id, id);

CREATE TABLE idempotency_keys (
  key VARCHAR(128) PRIMARY KEY,
  request_hash VARCHAR(64) NOT NULL,
  response_status INT,
  response_body TEXT,
  status VARCHAR(8) NOT NULL DEFAULT 'RUNNING'
    CHECK (status IN ('RUNNING', 'DONE')),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE pending_intents (
  id BIGSERIAL PRIMARY KEY,
  trip_id UUID NOT NULL REFERENCES trips(id),
  kind VARCHAR(32) NOT NULL,
  payload TEXT NOT NULL,
  dedup_key VARCHAR(128) NOT NULL UNIQUE,
  done BOOLEAN NOT NULL DEFAULT FALSE,
  executed_at TIMESTAMPTZ,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_pending_intents_open ON pending_intents (id) WHERE done = FALSE;

-- exactly-once effect claims: an intent is executed only if its dedup_key wins
-- the insert race here; recovery replays never double-fire.
CREATE TABLE intent_effects (
  dedup_key VARCHAR(128) PRIMARY KEY,
  claimed_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- DB-level backstop for the transition table (ADR-013: constraint AND guard).
CREATE FUNCTION enforce_trip_transition() RETURNS trigger AS $$
BEGIN
  IF OLD.status IS DISTINCT FROM NEW.status THEN
    IF NOT (
      (OLD.status = 'REQUESTED'        AND NEW.status IN ('MATCHING', 'CANCELLED_RIDER', 'EXPIRED')) OR
      (OLD.status = 'MATCHING'         AND NEW.status IN ('DRIVER_ASSIGNED', 'CANCELLED_RIDER', 'EXPIRED')) OR
      (OLD.status = 'DRIVER_ASSIGNED'  AND NEW.status IN ('DRIVER_ARRIVING', 'CANCELLED_RIDER', 'CANCELLED_DRIVER')) OR
      (OLD.status = 'DRIVER_ARRIVING'  AND NEW.status IN ('DRIVER_AT_PICKUP', 'CANCELLED_RIDER', 'CANCELLED_DRIVER')) OR
      (OLD.status = 'DRIVER_AT_PICKUP' AND NEW.status IN ('TRIP_STARTED', 'CANCELLED_RIDER', 'CANCELLED_DRIVER')) OR
      (OLD.status = 'TRIP_STARTED'     AND NEW.status = 'TRIP_COMPLETED')
    ) THEN
      RAISE EXCEPTION 'illegal trip transition % -> %', OLD.status, NEW.status
        USING ERRCODE = '23514';
    END IF;
  END IF;
  RETURN NEW;
END $$ LANGUAGE plpgsql;

CREATE TRIGGER trips_transition_guard BEFORE UPDATE ON trips
FOR EACH ROW EXECUTE FUNCTION enforce_trip_transition();

