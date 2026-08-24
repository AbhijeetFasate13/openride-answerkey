-- Guide 060: notification consumer contract — persistence IS the delivery
-- channel; event_id is the idempotency boundary (E-1 machinery).
CREATE TABLE IF NOT EXISTS notifications (
  event_id    UUID PRIMARY KEY,
  trip_id     UUID,
  event_type  TEXT NOT NULL,
  created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
