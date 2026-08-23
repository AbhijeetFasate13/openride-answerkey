package com.openride.matching.domain;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Stage 3: haversine distance primary, rating tiebreak (≤0.05), final
 * deterministic fallback by driver id.
 *
 * A-414 (pre-registered): "driver rating (tiebreak ≤ 0.05)" is interpreted as —
 * ratings are quantized to 0.05 buckets for the tiebreak, so two drivers whose
 * ratings differ by ≤0.05 are NOT distinguished by rating; the bucket value then
 * driver id make the total order deterministic.
 */
@Component
public class Scorer {

  public record Scored(Candidate candidate, double distanceMeters) {}

  private static final double EARTH_RADIUS_M = 6371000.0;

  public List<Scored> score(List<Candidate> candidates, double pickupLat, double pickupLng,
      Map<UUID, Double> ratings) {
    return candidates.stream()
        .map(c -> new Scored(c, haversine(pickupLat, pickupLng, c.lat(), c.lng())))
        .sorted(Comparator
            .comparingDouble(Scored::distanceMeters)
            .thenComparing(s -> -bucket(ratings.getOrDefault(s.candidate().driverId(), 0.0)))
            .thenComparing(s -> s.candidate().driverId()))
        .toList();
  }

  /** Rating quantized DOWN to its 0.05 bucket (deterministic). */
  static double bucket(double rating) {
    return Math.floor(rating / 0.05 + 1e-9) * 0.05;
  }

  public static double haversine(double lat1, double lng1, double lat2, double lng2) {
    double dLat = Math.toRadians(lat2 - lat1);
    double dLng = Math.toRadians(lng2 - lng1);
    double a = Math.pow(Math.sin(dLat / 2), 2)
        + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
            * Math.pow(Math.sin(dLng / 2), 2);
    return 2 * EARTH_RADIUS_M * Math.asin(Math.sqrt(a));
  }
}
