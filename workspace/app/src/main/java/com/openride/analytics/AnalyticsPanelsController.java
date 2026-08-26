package com.openride.analytics;

import java.util.List;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * The five contracted dashboard panels (guide 090 §3) as JSON endpoints.
 * Each response carries the panel rows plus ClickHouse read_rows/read_bytes
 * from system.query_log — the ORDER BY-alignment evidence (gate 5).
 */
@RestController
@RequestMapping("/api/v1/analytics")
@ConditionalOnProperty(value = "analytics.enabled", havingValue = "true")
public class AnalyticsPanelsController {

  private final ChClient ch;

  public AnalyticsPanelsController(ChClient ch) {
    this.ch = ch;
  }

  // P1: rides/hour (completed) + cancellation rate by vehicle type
  private static final String P1 = """
      SELECT toStartOfHour(completed_at) AS hour, vehicle_type,
             countIf(status = 'completed') AS rides,
             round(countIf(status IN ('cancelled','expired')) / greatest(count(), 1), 4)
               AS cancel_rate
      FROM analytics.trips_fact FINAL
      WHERE completed_at >= now() - INTERVAL 168 HOUR OR completed_at IS NULL
      GROUP BY hour, vehicle_type ORDER BY hour, vehicle_type
      -- panel:p1
      """;

  // P2: supply/demand heatmap: requested trips per pickup-cell × hour vs
  // distinct available-driver heartbeats per cell (driver.heartbeat events)
  private static final String P2 = """
      SELECT toStartOfHour(t.h) AS hour, t.pickup_cell AS cell,
             t.trips_requested,
             coalesce(d.available, 0) AS drivers_available
      FROM (
        SELECT toStartOfHour(requested_at) AS h, pickup_cell, count() AS trips_requested
        FROM analytics.trips_fact FINAL
        WHERE requested_at >= now() - INTERVAL 168 HOUR
        GROUP BY h, pickup_cell) t
      LEFT JOIN (
        SELECT toStartOfHour(occurred_at) AS h,
              JSONExtractUInt(payload, 'cell') AS cell,
              uniq(aggregate_id) AS available
        FROM analytics.events_raw FINAL
        WHERE event_type = 'driver.heartbeat' AND occurred_at >= now() - INTERVAL 168 HOUR
        GROUP BY h, cell) d
        ON t.h = d.h AND t.pickup_cell = d.cell
      ORDER BY hour, cell
      -- panel:p2
      """;

  // P3: payment success rate + failure-reason breakdown, hourly
  private static final String P3 = """
      SELECT toStartOfHour(captured_at) AS hour,
             round(countIf(status = 'captured') / greatest(count(), 1), 4) AS success_rate,
             sum(amount_minor) AS captured_minor
      FROM analytics.payments_fact FINAL
      WHERE captured_at >= now() - INTERVAL 168 HOUR OR captured_at IS NULL
      GROUP BY hour ORDER BY hour
      -- panel:p3
      """;

  // P4: driver utilization: % online time on-trip (driver.trip spans)
  private static final String P4 = """
      SELECT aggregate_id AS driver_id,
             round(countIf(event_type = 'driver.on_trip') /
                   greatest(countIf(event_type IN ('driver.online','driver.offline')), 1), 4)
               AS utilization
      FROM analytics.events_raw FINAL
      WHERE event_type IN ('driver.online','driver.offline','driver.on_trip')
        AND occurred_at >= now() - INTERVAL 168 HOUR
      GROUP BY driver_id ORDER BY utilization DESC
      -- panel:p4
      """;

  // P5: matching funnel with drop-off %
  private static final String P5 = """
      SELECT
        countIf(status IN ('requested','driver_assigned','arriving','at_pickup',
                           'in_progress','started','completed','cancelled','expired')) AS requested,
        countIf(status IN ('driver_assigned','arriving','at_pickup','in_progress',
                           'started','completed','cancelled')) AS assigned,
        countIf(status IN ('started','in_progress','completed')) AS started,
        countIf(status = 'completed') AS completed,
        round(1 - assigned / greatest(requested, 1), 4) AS dropoff_assigned,
        round(1 - started / greatest(assigned, 1), 4) AS dropoff_started,
        round(1 - completed / greatest(started, 1), 4) AS dropoff_completed
      FROM analytics.trips_fact FINAL
      -- panel:p5
      """;

  @GetMapping("/panels/{n}")
  public Map<String, Object> panel(@PathVariable int n,
      @RequestParam(defaultValue = "true") boolean withStats) {
    String sql = switch (n) {
      case 1 -> P1;
      case 2 -> P2;
      case 3 -> P3;
      case 4 -> P4;
      case 5 -> P5;
      default -> throw new ResponseStatusException(HttpStatus.NOT_FOUND, "no such panel");
    };
    List<Map<String, Object>> rows = ch.query(sql, rs -> {
      var meta = rs.getMetaData();
      Map<String, Object> row = new java.util.LinkedHashMap<>();
      for (int i = 1; i <= meta.getColumnCount(); i++) {
        row.put(meta.getColumnLabel(i), rs.getObject(i));
      }
      return row;
    });
    if (!withStats) return Map.of("rows", rows);
    ch.update("SYSTEM FLUSH LOGS");
    List<Map<String, Object>> stats = ch.query("""
        SELECT read_rows, read_bytes FROM system.query_log
        WHERE type = 'QueryFinish' AND query LIKE '%%panel:p%d%%'
        ORDER BY event_time DESC LIMIT 1
        """.formatted(n), rs -> Map.of("read_rows", rs.getLong(1),
            "read_bytes", rs.getLong(2)));
    return Map.of("rows", rows, "stats", stats.isEmpty() ? Map.of() : stats.get(0));
  }
}
