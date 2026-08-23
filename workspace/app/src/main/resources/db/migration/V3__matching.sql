-- Guide 040 matching support (see PROTOCOL_NOTES_040 A-401/A-402/A-403).
-- Later spec extends earlier contract: RESERVED joins the driver status
-- vocabulary; S2/S4 need a version column; all DB strategies need a place to
-- hang the reserving trip id.

ALTER TABLE drivers ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE drivers ADD COLUMN reserved_trip_id UUID;

ALTER TABLE drivers DROP CONSTRAINT drivers_status_check;
ALTER TABLE drivers ADD CONSTRAINT drivers_status_check
  CHECK (status IN ('OFFLINE', 'AVAILABLE', 'ON_TRIP', 'RESERVED'));

CREATE INDEX idx_drivers_status ON drivers (status) WHERE status = 'AVAILABLE';

CREATE TABLE trips (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  rider_id UUID NOT NULL REFERENCES users(id),
  pickup_lat NUMERIC(9, 6) NOT NULL,
  pickup_lng NUMERIC(9, 6) NOT NULL,
  dropoff_lat NUMERIC(9, 6) NOT NULL,
  dropoff_lng NUMERIC(9, 6) NOT NULL,
  vehicle_type VARCHAR(16) NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'MATCHING'
    CHECK (status IN ('MATCHING', 'ASSIGNED', 'EXPIRED')),
  driver_id UUID REFERENCES drivers(id),
  offered_driver_id UUID REFERENCES drivers(id),
  offer_expires_at TIMESTAMPTZ,
  assigned_at TIMESTAMPTZ,
  created_at TIMESTAMPTZ DEFAULT now()
);

CREATE INDEX idx_trips_rider_created ON trips (rider_id, created_at DESC);
