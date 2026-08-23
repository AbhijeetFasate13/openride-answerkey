package com.openride.matching.geo;

import com.uber.h3core.H3Core;
import com.uber.h3core.LengthUnit;
import com.uber.h3core.util.LatLng;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/** Thin wrapper over H3Core for candidate-cell math (guide 040 task 1). */
@Component
public class CellGrid {

  public static final int RESOLUTION = Integer.getInteger("matching.h3.resolution", 8);

  private final H3Core h3;

  public CellGrid() {
    try {
      this.h3 = H3Core.newInstance();
    } catch (IOException e) {
      throw new IllegalStateException("failed to init H3Core", e);
    }
  }

  public long cellFor(double lat, double lng, int resolution) {
    return h3.latLngToCell(lat, lng, resolution);
  }

  /** All cells within k rings of origin, inclusive (k-ring enumeration). */
  public List<Long> ring(long origin, int k) {
    return h3.gridDisk(origin, k);
  }

  public LatLng centerOf(long cell) {
    return h3.cellToLatLng(cell);
  }

  /** Average hex edge length in meters at the given resolution. */
  public double edgeLengthMeters(int resolution) {
    return h3.getHexagonEdgeLengthAvg(resolution, LengthUnit.m);
  }

  /**
   * Search radius that fully covers a k-ring disc around one cell: farthest
   * center distance is k*sqrt(3)*e; add one full edge as boundary margin.
   */
  public double coveringRadiusMeters(int k, int resolution) {
    double e = edgeLengthMeters(resolution);
    return k * Math.sqrt(3) * e + e;
  }

  public String cellToString(long cell) {
    return h3.h3ToString(cell);
  }

  public List<String> cellsToStrings(List<Long> cells) {
    List<String> out = new ArrayList<>(cells.size());
    for (long c : cells) out.add(h3.h3ToString(c));
    return out;
  }
}
