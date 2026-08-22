CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_trip_requests_requested_id
  ON trip_requests (requested_at DESC, id DESC);
