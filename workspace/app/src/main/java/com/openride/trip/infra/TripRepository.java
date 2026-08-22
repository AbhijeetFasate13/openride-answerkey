package com.openride.trip.infra;

import com.openride.common.pagination.CursorCodec;
import com.openride.common.pagination.PageResponse;
import com.openride.trip.api.CreateTripRequest;
import com.openride.trip.api.TripResponse;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
public class TripRepository {

  private static final RowMapper<TripResponse> MAPPER =
      (rs, i) ->
          new TripResponse(
              UUID.fromString(rs.getString("id")),
              UUID.fromString(rs.getString("rider_id")),
              rs.getDouble("pickup_lat"),
              rs.getDouble("pickup_lng"),
              rs.getDouble("dropoff_lat"),
              rs.getDouble("dropoff_lng"),
              rs.getString("status"),
              rs.getObject("requested_at", java.time.OffsetDateTime.class));

  private final JdbcTemplate jdbc;

  public TripRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public TripResponse insert(CreateTripRequest r) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO trip_requests
          (id, rider_id, pickup_lat, pickup_lng, dropoff_lat, dropoff_lng)
        VALUES (?, ?, ?, ?, ?, ?)
        """,
        id,
        r.riderId(),
        r.pickup().lat(),
        r.pickup().lng(),
        r.dropoff().lat(),
        r.dropoff().lng());
    return findById(id).orElseThrow();
  }

  public Optional<TripResponse> findById(UUID id) {
    List<TripResponse> rows =
        jdbc.query(
            """
            SELECT id, rider_id, pickup_lat, pickup_lng, dropoff_lat, dropoff_lng,
                   status, requested_at
              FROM trip_requests WHERE id = ?
            """,
            MAPPER,
            id);
    return rows.stream().findFirst();
  }

  public Optional<TripResponse> cancelIfRequested(UUID id) {
    int updated =
        jdbc.update(
            """
            UPDATE trip_requests
               SET status = 'CANCELLED', cancelled_at = now()
             WHERE id = ? AND status = 'REQUESTED'
            """,
            id);
    if (updated == 1) {
      return findById(id);
    }
    return Optional.empty();
  }

  public PageResponse<TripResponse> page(
      Optional<UUID> riderId,
      Optional<String> status,
      int limit,
      CursorCodec.PageToken token) {

    StringBuilder where = new StringBuilder();
    List<Object> args = new ArrayList<>();

    riderId.ifPresent(
        rid -> {
          where.append(where.isEmpty() ? " WHERE" : " AND").append(" rider_id = ?");
          args.add(rid);
        });
    status.ifPresent(
        s -> {
          where.append(where.isEmpty() ? " WHERE" : " AND").append(" status = ?");
          args.add(s);
        });
    if (token != null) {
      where.append(where.isEmpty() ? " WHERE" : " AND")
          .append(" (requested_at, id) < (?, ?)");
      args.add(Timestamp.from(token.requestedAt()));
      args.add(token.id());
    }

    String sql =
        """
        SELECT id, rider_id, pickup_lat, pickup_lng, dropoff_lat, dropoff_lng,
               status, requested_at
          FROM trip_requests
        """ + where + " ORDER BY requested_at DESC, id DESC LIMIT ?";

    args.add(limit + 1);
    List<TripResponse> rows = jdbc.query(sql, MAPPER, args.toArray());

    boolean hasMore = rows.size() > limit;
    List<TripResponse> items = hasMore ? rows.subList(0, limit) : rows;
    String nextCursor =
        hasMore
            ? CursorCodec.encode(
                new CursorCodec.PageToken(
                    items.getLast().requestedAt().toInstant(), items.getLast().id()))
            : null;
    return new PageResponse<>(items, nextCursor);
  }
}
