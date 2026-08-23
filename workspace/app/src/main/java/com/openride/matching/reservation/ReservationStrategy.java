package com.openride.matching.reservation;

import java.util.UUID;

/**
 * One interface, four strategies (guide 040 §3). Implementations MUST be safe
 * under arbitrary concurrency: at most one caller may observe {@code true} per
 * (driver, trip) pair while the reservation is held — invariant T-1.
 */
public interface ReservationStrategy {

  String id();

  /**
   * Attempt to reserve the driver for this trip.
   *
   * @return true if this caller won; false = deterministic rejection
   *         (driver taken / version conflict exhausted).
   */
  boolean reserve(UUID driverId, UUID tripId);

  /** Release a reservation previously won by this trip (idempotent). */
  void release(UUID driverId, UUID tripId);

  /**
   * Transition a held reservation into an assignment (driver → ON_TRIP).
   * Only valid when this trip still holds the reservation.
   */
  void confirmAssignment(UUID driverId, UUID tripId);
}
