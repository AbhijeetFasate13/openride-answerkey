package com.openride.matching.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.openride.matching.domain.Scorer.Scored;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ScorerTest {

  private final Scorer scorer = new Scorer();

  private Candidate c(double lat, double lng) {
    return new Candidate(UUID.randomUUID(), lat, lng, System.currentTimeMillis(), "CAR");
  }

  @Test
  void closerDriverWins() {
    var pickupLat = 12.9716;
    var pickupLng = 77.5946;
    var near = c(12.9720, 77.5946);
    var far = c(12.9950, 77.5946);
    List<Scored> out = scorer.score(List.of(far, near), pickupLat, pickupLng, Map.of());
    assertEquals(near.driverId(), out.get(0).candidate().driverId());
  }

  @Test
  void identicalDistanceHigherRatingWins() {
    double lat = 12.9716, lng = 77.5946;
    // longitude-mirrored around pickup → BITWISE-equal haversine distance
    var low = c(lat, lng + 0.001);
    var high = c(lat, lng - 0.001);
    List<Scored> out = scorer.score(List.of(low, high), lat, lng,
        Map.of(low.driverId(), 4.20, high.driverId(), 4.90));
    assertEquals(high.driverId(), out.get(0).candidate().driverId());
  }

  @Test
  void ratingDifferenceWithin005DoesNotDecide() {
    double lat = 12.9716, lng = 77.5946;
    var a = c(lat, lng + 0.001);
    var b = c(lat, lng - 0.001);
    // 4.52 and 4.54 fall into the SAME 0.05 bucket (4.50) → rating cannot
    // decide; driver id makes the total order deterministic.
    List<Scored> out1 = scorer.score(List.of(a, b), lat, lng,
        Map.of(a.driverId(), 4.52, b.driverId(), 4.54));
    List<Scored> out2 = scorer.score(List.of(b, a), lat, lng,
        Map.of(a.driverId(), 4.52, b.driverId(), 4.54));
    assertEquals(out1.get(0).candidate().driverId(), out2.get(0).candidate().driverId(),
        "order-independent result required");
    UUID expectedFirst = a.driverId().compareTo(b.driverId()) < 0 ? a.driverId() : b.driverId();
    assertEquals(expectedFirst, out1.get(0).candidate().driverId());
  }

  @Test
  void bucketQuantizesDownTo005Grid() {
    assertEquals(4.50, Scorer.bucket(4.54), 1e-9);
    assertEquals(4.55, Scorer.bucket(4.55), 1e-9);
    assertEquals(5.00, Scorer.bucket(5.00), 1e-9);
  }

  @Test
  void haversineKnownDistanceBengaluruToDelhi() {
    // ~1,740 km; loose bounds catch sign/formula errors
    double d = Scorer.haversine(12.9716, 77.5946, 28.6139, 77.2090);
    org.junit.jupiter.api.Assertions.assertTrue(d > 1_600_000 && d < 1_900_000,
        "BLR→DEL " + d);
  }
}
