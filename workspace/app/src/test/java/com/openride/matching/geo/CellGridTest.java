package com.openride.matching.geo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.uber.h3core.util.LatLng;
import java.util.HashSet;
import java.util.List;
import org.junit.jupiter.api.Test;

class CellGridTest {

  private final CellGrid grid = new CellGrid();

  @Test
  void knownLatLngMapsToKnownCell() {
    // Cross-verified against independent python h3 binding (see F-040-01).
    long cell = grid.cellFor(37.775938728941755, -122.4395422914775, 9);
    assertEquals("892830829d7ffff", grid.cellToString(cell));
  }

  @Test
  void bengaluruPointLandsNearItsCellCenter() {
    long cell = grid.cellFor(12.9716, 77.5946, 8);
    LatLng center = grid.centerOf(cell);
    double meters = haversineMeters(12.9716, 77.5946, center.lat, center.lng);
    assertTrue(meters < 600, "center distance " + meters);
  }

  @Test
  void ringEnumerationSizesAndUniqueness() {
    long origin = grid.cellFor(12.9716, 77.5946, 8);
    List<Long> k1 = grid.ring(origin, 1);
    List<Long> k2 = grid.ring(origin, 2);

    assertEquals(7, k1.size());
    assertEquals(19, k2.size());
    assertEquals(k2.size(), new HashSet<>(k2).size(), "no duplicates");
    assertTrue(k2.containsAll(k1));
    assertTrue(k1.contains(origin));
  }

  @Test
  void coveringRadiusCoversWholeRing() {
    int res = 8;
    int k = 2;
    long origin = grid.cellFor(12.9716, 77.5946, res);
    double radius = grid.coveringRadiusMeters(k, res);

    for (long c : grid.ring(origin, k)) {
      LatLng center = grid.centerOf(c);
      double d = haversineMeters(
          grid.centerOf(origin).lat, grid.centerOf(origin).lng, center.lat, center.lng);
      assertTrue(d <= radius, "cell center " + d + " exceeds radius " + radius);
    }
  }

  private static double haversineMeters(double lat1, double lng1, double lat2, double lng2) {
    double r = 6371000.0;
    double dLat = Math.toRadians(lat2 - lat1);
    double dLng = Math.toRadians(lng2 - lng1);
    double a =
        Math.pow(Math.sin(dLat / 2), 2)
            + Math.cos(Math.toRadians(lat1))
                * Math.cos(Math.toRadians(lat2))
                * Math.pow(Math.sin(dLng / 2), 2);
    return 2 * r * Math.asin(Math.sqrt(a));
  }
}
