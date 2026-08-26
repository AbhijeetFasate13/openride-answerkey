package com.openride.analytics;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Thin ClickHouse client (guide 090). One URL, plain JDBC over the HTTP
 * port; statements are short-lived so container restarts never poison state.
 * Enabled only when analytics.enabled=true (tests + dev compose profile),
 * keeping the transactional path free of OLAP dependencies by default.
 */
@Component
@ConditionalOnProperty(value = "analytics.enabled", havingValue = "true")
public class ChClient {

  private final String url;
  private final String user;
  private final String password;

  public ChClient(
      @Value("${analytics.clickhouse.url:jdbc:clickhouse://127.0.0.1:8123/analytics}") String url,
      @Value("${analytics.clickhouse.user:default}") String user,
      @Value("${analytics.clickhouse.password:}") String password) {
    this.url = url;
    this.user = user;
    this.password = password;
  }

  public <T> List<T> query(String sql, RsMapper<T> mapper) {
    try (Connection c = DriverManager.getConnection(url, user, password);
         Statement st = c.createStatement();
         ResultSet rs = st.executeQuery(sql)) {
      List<T> rows = new ArrayList<>();
      while (rs.next()) rows.add(mapper.map(rs));
      return rows;
    } catch (Exception e) {
      throw new IllegalStateException("clickhouse query failed: "
          + e.getMessage() + " :: " + sql, e);
    }
  }

  public long scalar(String sql) {
    try (Connection c = DriverManager.getConnection(url, user, password);
         Statement st = c.createStatement();
         ResultSet rs = st.executeQuery(sql)) {
      rs.next();
      return rs.getLong(1);
    } catch (Exception e) {
      throw new IllegalStateException("clickhouse scalar failed: " + sql, e);
    }
  }

  public int update(String sql) {
    try (Connection c = DriverManager.getConnection(url, user, password);
         Statement st = c.createStatement()) {
      return st.executeUpdate(sql);
    } catch (Exception e) {
      throw new IllegalStateException("clickhouse update failed: " + sql, e);
    }
  }

  public void insertRawBatch(List<String[]> rows) {   // event_id,type,agg,occurred,payload
    String sql = "INSERT INTO analytics.events_raw "
        + "(event_id, event_type, aggregate_id, occurred_at, payload) VALUES (?,?,?,?,?)";
    try (Connection c = DriverManager.getConnection(url, user, password);
         PreparedStatement ps = c.prepareStatement(sql)) {
      for (String[] r : rows) {
        ps.setString(1, r[0]);
        ps.setString(2, r[1]);
        ps.setString(3, r[2]);
        ps.setString(4, r[3]);
        ps.setString(5, r[4]);
        ps.addBatch();
      }
      ps.executeBatch();
    } catch (Exception e) {
      throw new IllegalStateException("clickhouse raw insert failed: " + e.getMessage()
          + (e.getCause() == null ? "" : " / " + e.getCause().getMessage()), e);
    }
  }

  /** Fold one trip aggregate from raw events into a fresh fact snapshot. */
  public void foldTrip(String tripId) {
    update("""
        INSERT INTO analytics.trips_fact
        SELECT
          replaceOne(aggregate_id, 'trip_', '') AS trip_id,
          min(if(event_type = 'trip.requested', occurred_at, NULL)) AS requested_at,
          max(if(event_type = 'trip.completed', occurred_at, NULL)) AS completed_at,
          max(if(event_type IN ('trip.cancelled','trip.expired'), occurred_at, NULL)) AS cancelled_at,
          coalesce(nullIf(JSONExtractString(
            argMax(if(event_type IN ('trip.cancelled','trip.expired'), payload, '{}'), occurred_at),
            'by'), 'system')) AS cancel_by,
          coalesce(nullIf(JSONExtractString(
            argMaxIf(payload, occurred_at, JSONHas(payload, 'vehicle_type')),
            'vehicle_type'), ''), 'unknown') AS vehicle_type,
          toUInt64(JSONExtractUInt(
            argMaxIf(payload, occurred_at, JSONHas(payload, 'pickup_cell')), 'pickup_cell')) AS pickup_cell,
          toUInt64(JSONExtractUInt(
            argMaxIf(payload, occurred_at, JSONHas(payload, 'dropoff_cell')), 'dropoff_cell')) AS dropoff_cell,
          toUInt64(max(JSONExtractUInt(payload, 'fare_minor'))) AS fare_minor,
          argMax(splitByChar('.', event_type)[2], occurred_at) AS status
        FROM analytics.events_raw FINAL
        WHERE event_type LIKE 'trip.%%' AND aggregate_id = '%s'
        GROUP BY aggregate_id
        """.formatted(tripId.replace("'", "")));
  }

  /** Fold one payment aggregate into payments_fact. */
  public void foldPayment(String paymentId) {
    update("""
        INSERT INTO analytics.payments_fact
        SELECT
          replaceOne(aggregate_id, 'payment_', '') AS payment_id,
          coalesce(nullIf(JSONExtractString(argMax(payload, occurred_at), 'trip_id'), ''), '') AS trip_id,
          max(if(event_type = 'payment.captured', occurred_at, NULL)) AS captured_at,
          toUInt64(max(coalesce(JSONExtractUInt(payload, 'amount_minor'), 0))) AS amount_minor,
          toUInt64(max(coalesce(JSONExtractUInt(payload, 'fee_minor'), 0))) AS fee_minor,
          argMax(splitByChar('.', event_type)[2], occurred_at) AS status
        FROM analytics.events_raw FINAL
        WHERE event_type LIKE 'payment.%%' AND aggregate_id = '%s'
        GROUP BY aggregate_id
        """.formatted(paymentId.replace("'", "")));
  }

  /** Full rebuild from raw events (idempotent-rebuild drill, A-893). */
  public void rebuildFacts() {
    update("TRUNCATE TABLE analytics.trips_fact");
    update("TRUNCATE TABLE analytics.payments_fact");
    List<String> trips = query(
        "SELECT DISTINCT aggregate_id FROM analytics.events_raw FINAL "
            + "WHERE event_type LIKE 'trip.%'", rs -> rs.getString(1));
    for (String t : trips) foldTrip(t);
    List<String> pays = query(
        "SELECT DISTINCT aggregate_id FROM analytics.events_raw FINAL "
            + "WHERE event_type LIKE 'payment.%'", rs -> rs.getString(1));
    for (String p : pays) foldPayment(p);
  }

  @FunctionalInterface public interface RsMapper<T> { T map(ResultSet rs) throws Exception; }
}
