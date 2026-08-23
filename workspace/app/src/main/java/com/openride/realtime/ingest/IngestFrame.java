package com.openride.realtime.ingest;

import java.util.UUID;

/**
 * A parsed, validated driver-location frame en route to Redis.
 * entryNanos is the server-side parse timestamp used for the contracted
 * end-to-end ingest latency (frame → readable by nearby).
 */
public record IngestFrame(
    UUID driverId,
    double lat,
    double lng,
    long ts,
    long entryNanos) {

  public static IngestFrame of(UUID driverId, double lat, double lng, long ts) {
    return new IngestFrame(driverId, lat, lng, ts, System.nanoTime());
  }
}
