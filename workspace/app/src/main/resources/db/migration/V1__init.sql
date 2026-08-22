CREATE EXTENSION IF NOT EXISTS citext;

CREATE TABLE users (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  email CITEXT UNIQUE NOT NULL,
  phone VARCHAR(20) UNIQUE NOT NULL,
  name VARCHAR(120) NOT NULL,
  created_at TIMESTAMPTZ DEFAULT now()
);

CREATE TABLE drivers (
  id UUID PRIMARY KEY REFERENCES users(id),
  license_number VARCHAR(32) UNIQUE NOT NULL,
  rating NUMERIC(3,2) NOT NULL DEFAULT 5.00,
  status VARCHAR(16) NOT NULL DEFAULT 'OFFLINE'
    CHECK (status IN ('OFFLINE','AVAILABLE','ON_TRIP')),
  created_at TIMESTAMPTZ DEFAULT now()
);

CREATE TABLE vehicles (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  driver_id UUID NOT NULL REFERENCES drivers(id),
  make VARCHAR(40),
  model VARCHAR(40),
  plate VARCHAR(16) UNIQUE NOT NULL,
  type VARCHAR(16) CHECK (type IN ('BIKE','AUTO','CAR')),
  created_at TIMESTAMPTZ DEFAULT now()
);

CREATE TABLE trip_requests (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  rider_id UUID NOT NULL REFERENCES users(id),
  pickup_lat NUMERIC(9,6) NOT NULL,
  pickup_lng NUMERIC(9,6) NOT NULL,
  dropoff_lat NUMERIC(9,6) NOT NULL,
  dropoff_lng NUMERIC(9,6) NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'REQUESTED'
    CHECK (status IN ('REQUESTED','CANCELLED','EXPIRED')),
  requested_at TIMESTAMPTZ DEFAULT now(),
  cancelled_at TIMESTAMPTZ
);

CREATE INDEX idx_trip_requests_rider_requested
  ON trip_requests (rider_id, requested_at DESC);

CREATE INDEX idx_trip_requests_open_requested
  ON trip_requests (requested_at DESC) WHERE status = 'REQUESTED';
