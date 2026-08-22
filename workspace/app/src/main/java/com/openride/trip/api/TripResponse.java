package com.openride.trip.api;

import java.time.OffsetDateTime;
import java.util.UUID;

public record TripResponse(
    UUID id,
    UUID riderId,
    double pickupLat,
    double pickupLng,
    double dropoffLat,
    double dropoffLng,
    String status,
    OffsetDateTime requestedAt) {}
