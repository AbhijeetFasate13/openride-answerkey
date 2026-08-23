package com.openride.trip.fsm;

public class IllegalTransitionException extends RuntimeException {
  public final TripStatus from;
  public final TripStatus to;

  public IllegalTransitionException(TripStatus from, TripStatus to) {
    super("illegal transition " + from + " -> " + to);
    this.from = from;
    this.to = to;
  }
}
