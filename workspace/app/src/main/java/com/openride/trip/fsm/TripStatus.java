package com.openride.trip.fsm;

import java.util.Map;
import java.util.Set;

public enum TripStatus {
  REQUESTED,
  MATCHING,
  DRIVER_ASSIGNED,
  DRIVER_ARRIVING,
  DRIVER_AT_PICKUP,
  TRIP_STARTED,
  TRIP_COMPLETED,
  CANCELLED_RIDER,
  CANCELLED_DRIVER,
  EXPIRED;

  private static final Map<TripStatus, Set<TripStatus>> LEGAL = Map.of(
      REQUESTED, Set.of(MATCHING, CANCELLED_RIDER, EXPIRED),
      MATCHING, Set.of(DRIVER_ASSIGNED, CANCELLED_RIDER, EXPIRED),
      DRIVER_ASSIGNED, Set.of(DRIVER_ARRIVING, CANCELLED_RIDER, CANCELLED_DRIVER),
      DRIVER_ARRIVING, Set.of(DRIVER_AT_PICKUP, CANCELLED_RIDER, CANCELLED_DRIVER),
      DRIVER_AT_PICKUP, Set.of(TRIP_STARTED, CANCELLED_RIDER, CANCELLED_DRIVER),
      TRIP_STARTED, Set.of(TRIP_COMPLETED),
      TRIP_COMPLETED, Set.of(),
      CANCELLED_RIDER, Set.of(),
      CANCELLED_DRIVER, Set.of(),
      EXPIRED, Set.of());

  public static boolean isLegal(TripStatus from, TripStatus to) {
    return LEGAL.get(from).contains(to);
  }

  public boolean isTerminal() {
    return LEGAL.get(this).isEmpty();
  }
}
