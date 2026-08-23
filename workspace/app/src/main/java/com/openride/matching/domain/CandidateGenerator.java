package com.openride.matching.domain;

import com.openride.matching.geo.CellGrid;
import com.openride.realtime.infra.LocationStore;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Metrics;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.stereotype.Component;

/**
 * Stage 1+2 of the pipeline: rider pickup → H3 cell + k-ring 2 → hot-state
 * lookup, then cheap-first filtering (availability, vehicle type, freshness).
 *
 * A-405: search radius = covering radius of the k-ring disc (k*sqrt(3)*e + e),
 * which is the GEOSEARCH realization of "cell + k-ring 2" over the geo-set.
 */
@Component
public class CandidateGenerator {

  public static final long FRESHNESS_WINDOW_MS = 60_000;

  private final CellGrid grid;
  private final StringRedisTemplate redis;

  public CandidateGenerator(CellGrid grid, StringRedisTemplate redis) {
    this.grid = grid;
    this.redis = redis;
  }

  public List<Candidate> generate(double lat, double lng, String vehicleType) {
    int k = 2;
    int res = CellGrid.RESOLUTION;
    double radiusMeters = grid.coveringRadiusMeters(k, res);

    GeoResults<RedisGeoCommands.GeoLocation<String>> results = redis.opsForGeo()
        .search(LocationStore.GEO_KEY,
            GeoReference.fromCoordinate(new org.springframework.data.geo.Point(lng, lat)),
            new Distance(radiusMeters, Metrics.NEUTRAL),
            // cap = nearest 64: ample for scoring, keeps the pipelined hash
            // fetch + ratings IN(...) bounded under load (e2e calibration)
            RedisGeoCommands.GeoSearchCommandArgs.newGeoSearchArgs()
                .sortAscending().limit(64));

    List<UUID> ids = new ArrayList<>();
    if (results != null) {
      for (var r : results) {
        try {
          ids.add(UUID.fromString(r.getContent().getName()));
        } catch (IllegalArgumentException ignored) {
        }
      }
    }
    if (ids.isEmpty()) return List.of();

    // one pipelined roundtrip for all candidates (F-030-06 lesson)
    List<Object> hashes = redis.executePipelined(
        (org.springframework.data.redis.core.RedisCallback<Object>) conn -> {
          for (UUID id : ids) {
            conn.hashCommands()
                .hGetAll(("pos:" + id).getBytes(java.nio.charset.StandardCharsets.UTF_8));
          }
          return null;
        });

    long now = System.currentTimeMillis();
    List<Candidate> out = new ArrayList<>();
    for (int i = 0; i < ids.size(); i++) {
      @SuppressWarnings("unchecked")
      var pos = (java.util.Map<Object, Object>) hashes.get(i);
      if (pos == null || !pos.containsKey("ts")) continue; // TTL ghost
      if (!"1".equals(str(pos.get("avail")))) continue; // availability
      if (vehicleType != null && !vehicleType.isBlank()
          && !vehicleType.equals(str(pos.get("type")))) continue; // vehicle type
      long ts = Long.parseLong(str(pos.get("ts")));
      if (now - ts > FRESHNESS_WINDOW_MS) continue; // freshness < 60s
      String ratingStr = str(pos.get("rating"));
      out.add(new Candidate(ids.get(i),
          Double.parseDouble(str(pos.get("lat"))),
          Double.parseDouble(str(pos.get("lng"))),
          ts, str(pos.getOrDefault("type", "")),
          ratingStr == null ? null : Double.parseDouble(ratingStr)));
    }
    return out;
  }

  private static String str(Object o) {
    return o == null ? null : o.toString();
  }
}
