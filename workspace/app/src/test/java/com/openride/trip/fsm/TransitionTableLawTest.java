package com.openride.trip.fsm;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TransitionTableLawTest {

  private static final Map<TripStatus, Set<TripStatus>> CONTRACT = Map.of(
      TripStatus.REQUESTED,
      Set.of(TripStatus.MATCHING, TripStatus.CANCELLED_RIDER, TripStatus.EXPIRED),
      TripStatus.MATCHING,
      Set.of(TripStatus.DRIVER_ASSIGNED, TripStatus.CANCELLED_RIDER, TripStatus.EXPIRED),
      TripStatus.DRIVER_ASSIGNED,
      Set.of(TripStatus.DRIVER_ARRIVING, TripStatus.CANCELLED_RIDER, TripStatus.CANCELLED_DRIVER),
      TripStatus.DRIVER_ARRIVING,
      Set.of(TripStatus.DRIVER_AT_PICKUP, TripStatus.CANCELLED_RIDER, TripStatus.CANCELLED_DRIVER),
      TripStatus.DRIVER_AT_PICKUP,
      Set.of(TripStatus.TRIP_STARTED, TripStatus.CANCELLED_RIDER, TripStatus.CANCELLED_DRIVER),
      TripStatus.TRIP_STARTED, Set.of(TripStatus.TRIP_COMPLETED),
      TripStatus.TRIP_COMPLETED, Set.of(),
      TripStatus.CANCELLED_RIDER, Set.of(),
      TripStatus.CANCELLED_DRIVER, Set.of(),
      TripStatus.EXPIRED, Set.of());

  @Test
  void exhaustivePairwiseLawMatchesContract() {
    for (TripStatus from : TripStatus.values()) {
      for (TripStatus to : TripStatus.values()) {
        boolean expected = CONTRACT.get(from).contains(to);
        assertThat(TripStatus.isLegal(from, to))
            .as("%s -> %s", from, to)
            .isEqualTo(expected);
      }
    }
  }

  @Test
  void terminalStatesAreExactlyTheEmptyOnes() {
    for (TripStatus s : TripStatus.values()) {
      assertThat(s.isTerminal()).isEqualTo(CONTRACT.get(s).isEmpty());
    }
  }

  @Test
  void selfTransitionsAreNeverLegal() {
    for (TripStatus s : TripStatus.values()) {
      assertThat(TripStatus.isLegal(s, s)).isFalse();
    }
  }
}
