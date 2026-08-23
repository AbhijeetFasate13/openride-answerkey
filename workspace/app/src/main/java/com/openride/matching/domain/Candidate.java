package com.openride.matching.domain;

import java.util.UUID;

/** A hot-state candidate driver (guide 040 §3 stage 1–2 output). */
public record Candidate(UUID driverId, double lat, double lng, long lastSeenMs, String vehicleType) {}
