package com.openride.trip.api;

import java.util.UUID;

public record CreateTripRequest(
    UUID riderId, Coord pickup, Coord dropoff) {}
