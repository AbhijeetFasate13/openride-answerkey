package com.openride.trip.fsm.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.openride.trip.fsm.IdempotencyMismatchException;
import com.openride.trip.fsm.IdempotencyStore;
import com.openride.trip.fsm.IllegalTransitionException;
import com.openride.trip.fsm.IntentExecutor;
import com.openride.trip.fsm.TripNotFoundException;
import com.openride.trip.fsm.TripStatus;
import com.openride.trip.fsm.TransitService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class TripLifecycleController {

  record CancelRequest(String by) {}
  record AssignRequest(UUID driver_id) {}

  private final TransitService transit;
  private final IdempotencyStore idem;
  private final IntentExecutor intents;
  private final JdbcTemplate jdbc;
  private final TransactionTemplate tx;

  public TripLifecycleController(TransitService transit, IdempotencyStore idem,
      IntentExecutor intents, JdbcTemplate jdbc, TransactionTemplate tx) {
    this.transit = transit;
    this.idem = idem;
    this.intents = intents;
    this.jdbc = jdbc;
    this.tx = tx;
  }

  @PostMapping("/api/v1/trips/{id}/assign")
  public ResponseEntity<String> assign(@PathVariable UUID id,
      @RequestHeader("Idempotency-Key") String key,
      @RequestBody AssignRequest body) {
    requireDriver(body.driver_id());
    return execute(key, "assign:" + id + ":" + body.driver_id(), () -> {
      boolean ok = transit.transitGuarded(id, TripStatus.DRIVER_ASSIGNED, body.driver_id(),
          "SYSTEM", key, null);
      if (!ok) return conflictStale(id);
      return ResponseEntity.ok(statusBody(id));
    });
  }

  @PostMapping("/api/v1/trips/{id}/arriving")
  public ResponseEntity<String> arriving(@PathVariable UUID id,
      @RequestHeader("Idempotency-Key") String key) {
    return simple(id, key, TripStatus.DRIVER_ARRIVING, "DRIVER", null);
  }

  @PostMapping("/api/v1/trips/{id}/at-pickup")
  public ResponseEntity<String> atPickup(@PathVariable UUID id,
      @RequestHeader("Idempotency-Key") String key) {
    return simple(id, key, TripStatus.DRIVER_AT_PICKUP, "DRIVER", null);
  }

  @PostMapping("/api/v1/trips/{id}/start")
  public ResponseEntity<String> start(@PathVariable UUID id,
      @RequestHeader("Idempotency-Key") String key) {
    return simple(id, key, TripStatus.TRIP_STARTED, "DRIVER", null);
  }

  @PostMapping("/api/v1/trips/{id}/complete")
  public ResponseEntity<String> complete(@PathVariable UUID id,
      @RequestHeader("Idempotency-Key") String key) {
    return simple(id, key, TripStatus.TRIP_COMPLETED, "RIDER",
        () -> intents.record(id, "NOTIFICATION", "{\"event\":\"trip_completed\",\"trip_id\":\"" + id + "\"}",
            "notify-completed-" + id));
  }

  @PostMapping("/api/v1/trips/{id}/cancel")
  public ResponseEntity<String> cancel(@PathVariable UUID id,
      @RequestHeader("Idempotency-Key") String key,
      @RequestBody CancelRequest body) {
    if (body.by() == null) return problem(HttpStatus.BAD_REQUEST, "missing cancel actor");
    switch (body.by()) {
      case "RIDER", "DRIVER" -> { }
      default -> {
        return problem(HttpStatus.BAD_REQUEST,
            "actor '" + body.by() + "' has no contracted cancellation state");
      }
    }
    TripStatus target = body.by().equals("RIDER") ? TripStatus.CANCELLED_RIDER
        : TripStatus.CANCELLED_DRIVER;
    return execute(key, "cancel:" + id + ":" + target, () -> {
      boolean ok = transit.transit(id, target, body.by(), key);
      if (!ok) return conflictStale(id);
      return ResponseEntity.ok(statusBody(id));
    });
  }

  @GetMapping("/api/v1/trips/{id}")
  public ResponseEntity<String> get(@PathVariable UUID id) {
    try {
      return ResponseEntity.ok(statusBody(id));
    } catch (org.springframework.dao.EmptyResultDataAccessException e) {
      throw new TripNotFoundException(id);
    }
  }

  private ResponseEntity<String> simple(UUID id, String key, TripStatus target, String actor,
      Runnable inTxExtra) {
    return execute(key, target.name().toLowerCase() + ":" + id + ":" + actor, () -> {
      boolean legal = transit.transit(id, target, actor, key, inTxExtra);
      if (!legal) return conflictStale(id);
      if (inTxExtra != null
          && org.springframework.transaction.support.TransactionSynchronizationManager
              .isSynchronizationActive()) {
        org.springframework.transaction.support.TransactionSynchronizationManager
            .registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization() {
              @Override
              public void afterCommit() {
                intents.executePendingForTrip(id);
              }
            });
      }
      return ResponseEntity.ok(statusBody(id));
    });
  }

  private void requireDriver(UUID driverId) {
    if (driverId == null) throw new IllegalArgumentException("driver_id required");
  }

  private ResponseEntity<String> conflictStale(UUID tripId) {
    return problem(HttpStatus.CONFLICT, "trip state changed concurrently: " + tripId);
  }

  private String statusBody(UUID tripId) {
    Map<String, Object> trip = jdbc.queryForMap(
        "SELECT id, rider_id, status, driver_id, offered_driver_id, pickup_lat, pickup_lng, "
            + "dropoff_lat, dropoff_lng FROM trips WHERE id = ?", tripId);
    List<Map<String, Object>> log = jdbc.queryForList(
        "SELECT from_status, to_status, actor, idempotency_key, occurred_at "
            + "FROM trip_transitions WHERE trip_id = ? ORDER BY id", tripId);
    StringBuilder sb = new StringBuilder("{");
    sb.append("\"status\":\"").append(trip.get("status")).append("\"");
    Object driver = trip.get("driver_id");
    sb.append(",\"driver_id\":").append(driver == null ? "null" : "\"" + driver + "\"");
    Object offered = trip.get("offered_driver_id");
    if (offered != null) {
      sb.append(",\"offered_driver_id\":\"").append(offered).append("\"");
    }
    if ("DRIVER_ASSIGNED".equals(trip.get("status"))) {
      double d = haversineKm(asDouble(trip.get("pickup_lat")), asDouble(trip.get("pickup_lng")),
          asDouble(trip.get("dropoff_lat")), asDouble(trip.get("dropoff_lng")));
      sb.append(",\"eta_s\":").append(Math.round(d / 25.0 * 3600));
    }
    sb.append(",\"transition_log\":[");
    for (int i = 0; i < log.size(); i++) {
      Map<String, Object> r = log.get(i);
      if (i > 0) sb.append(",");
      sb.append("{\"from\":\"").append(r.get("from_status"))
          .append("\",\"to\":\"").append(r.get("to_status"))
          .append("\",\"actor\":\"").append(r.get("actor"))
          .append("\",\"idempotency_key\":\"").append(r.get("idempotency_key"))
          .append("\",\"occurred_at\":\"").append(r.get("occurred_at")).append("\"}");
    }
    sb.append("]}");
    return sb.toString();
  }

  private static double asDouble(Object o) {
    return ((Number) o).doubleValue();
  }

  private static double haversineKm(double lat1, double lng1, double lat2, double lng2) {
    double r = 6371.0;
    double dLat = Math.toRadians(lat2 - lat1);
    double dLng = Math.toRadians(lng2 - lng1);
    double a = Math.pow(Math.sin(dLat / 2), 2)
        + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
            * Math.pow(Math.sin(dLng / 2), 2);
    return 2 * r * Math.asin(Math.sqrt(a));
  }

  private ResponseEntity<String> execute(String key, String hashSeed,
      Supplier<ResponseEntity<String>> action) {
    String hash = sha256(hashSeed);
    IdempotencyStore.Begin begin = idem.begin(key, hash);
    return switch (begin) {
      case DONE -> verbatim(idem.stored(key).orElseThrow());
      case RUNNING -> {
        var waited = idem.awaitDone(key, Duration.ofSeconds(10));
        yield waited.<ResponseEntity<String>>map(this::verbatim)
            .orElseGet(() -> problem(HttpStatus.CONFLICT, "duplicate request still in progress"));
      }
      case INSERTED -> runRecorded(key, action);
    };
  }

  private ResponseEntity<String> runRecorded(String key, Supplier<ResponseEntity<String>> action) {
    Holder<ResponseEntity<String>> out = new Holder<>();
    tx.executeWithoutResult(status -> {
      try {
        ResponseEntity<String> r = action.get();
        idem.completeInTx(key, r.getStatusCode().value(), r.getBody());
        out.set(r);
      } catch (TripNotFoundException | IllegalTransitionException e) {
        status.setRollbackOnly();
        ResponseEntity<String> p = toProblem(e);
        idem.completeFresh(key, p.getStatusCode().value(), p.getBody());
        out.set(p);
      } catch (RuntimeException e) {
        status.setRollbackOnly();
        idem.fail(key);
        throw e;
      }
    });
    return out.get();
  }

  private static class Holder<T> {
    T value;
    void set(T v) { value = v; }
    T get() { return value; }
  }

  private ResponseEntity<String> verbatim(IdempotencyStore.Stored s) {
    return ResponseEntity.status(s.status()).body(s.body());
  }

  private ResponseEntity<String> toProblem(Exception e) {
    if (e instanceof IllegalTransitionException ite && ite.from != null) {
      ProblemDetail pd = ProblemDetail.forStatus(HttpStatus.CONFLICT);
      pd.setTitle("Illegal transition");
      pd.setProperty("current_state", ite.from.name());
      pd.setProperty("requested_state", ite.to.name());
      return ResponseEntity.status(HttpStatus.CONFLICT)
          .contentType(org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON)
          .body(toJson(pd));
    }
    if (e instanceof TripNotFoundException) {
      ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
      return ResponseEntity.status(HttpStatus.NOT_FOUND)
          .contentType(org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON)
          .body(toJson(pd));
    }
    ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    return ResponseEntity.status(HttpStatus.CONFLICT)
        .contentType(org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON)
        .body(toJson(pd));
  }

  private String toJson(ProblemDetail pd) {
    StringBuilder sb = new StringBuilder("{");
    sb.append("\"type\":\"").append(pd.getType()).append("\"");
    if (pd.getTitle() != null) sb.append(",\"title\":\"").append(pd.getTitle()).append("\"");
    if (pd.getDetail() != null) sb.append(",\"detail\":\"").append(pd.getDetail()).append("\"");
    if (pd.getProperties() != null) {
      for (var entry : pd.getProperties().entrySet()) {
        sb.append(",\"").append(entry.getKey()).append("\":\"").append(entry.getValue()).append("\"");
      }
    }
    return sb.append("}").toString();
  }

  private ResponseEntity<String> problem(HttpStatus s, String detail) {
    ProblemDetail pd = ProblemDetail.forStatusAndDetail(s, detail);
    return ResponseEntity.status(s)
        .contentType(org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON)
        .body(toJson(pd));
  }

  @ExceptionHandler({IllegalTransitionException.class})
  ResponseEntity<String> illegal(IllegalTransitionException e) {
    return toProblem(e);
  }

  @ExceptionHandler({TripNotFoundException.class})
  ResponseEntity<String> notFound(TripNotFoundException e) {
    return toProblem(e);
  }

  @ExceptionHandler(IdempotencyMismatchException.class)
  ResponseEntity<String> mismatch(IdempotencyMismatchException e) {
    return problem(HttpStatus.UNPROCESSABLE_ENTITY, e.getMessage());
  }

  @ExceptionHandler(IllegalArgumentException.class)
  ResponseEntity<String> badRequest(IllegalArgumentException e) {
    return problem(HttpStatus.BAD_REQUEST, e.getMessage());
  }

  private static String sha256(String seed) {
    try {
      var d = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(d.digest(seed.getBytes(StandardCharsets.UTF_8)));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
