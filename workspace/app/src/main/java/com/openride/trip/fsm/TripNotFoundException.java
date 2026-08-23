package com.openride.trip.fsm;

public class TripNotFoundException extends RuntimeException {
  public TripNotFoundException(java.util.UUID tripId) {
    super("trip not found: " + tripId);
  }
}
