package com.openride.saga;

import com.openride.trip.fsm.TransitService;
import com.openride.trip.fsm.TripStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/**
 * Orchestrated booking saga (contract §3): reserve driver → authorize
 * payment → confirm trip. Any failure ⇒ compensations in reverse order.
 * Compensation failure ⇒ compensation_dlq + FAILED_PARKED (never silent).
 */
@Service
public class BookingSagaOrchestrator {

  private final JdbcTemplate jdbc;
  private final TransactionTemplate tx;
  private final com.openride.payment.api.PaymentApiService payments;

  private final TransitService transit;

  public BookingSagaOrchestrator(JdbcTemplate jdbc, TransactionTemplate tx,
      com.openride.payment.api.PaymentApiService payments, TransitService transit) {
    this.jdbc = jdbc;
    this.tx = tx;
    this.payments = payments;
    this.transit = transit;
  }

  public Map<String, Object> run(UUID riderId, String pickup, String dropoff,
      String failAtStep, String failCompensationAt) {
    UUID sagaId = UUID.randomUUID();
    jdbc.update("INSERT INTO booking_sagas (id, rider_id, pickup, dropoff) VALUES (?, ?, ?, ?)",
        sagaId, riderId, pickup, dropoff);
    UUID driverId = null, paymentId = null, tripId = null;
    List<String> done = new ArrayList<>();
    try {
      // ---- step 1: reserve driver (guide 040 machinery) ----
      if ("RESERVE_DRIVER".equals(failAtStep)) throw new SagaStepFailure("chaos: reserve");
      driverId = jdbc.queryForObject(
          "SELECT id FROM drivers WHERE status='AVAILABLE' ORDER BY created_at LIMIT 1 FOR UPDATE SKIP LOCKED",
          UUID.class);
      jdbc.update("UPDATE drivers SET status='RESERVED' WHERE id=?", driverId);
      done.add("RESERVE_DRIVER");
      audit(sagaId, "RESERVE_DRIVER", "FORWARD", "OK", driverId.toString());

      // ---- step 2: authorize payment ----
      if ("AUTHORIZE_PAYMENT".equals(failAtStep)) throw new SagaStepFailure("chaos: authorize");
      paymentId = UUID.randomUUID();
      jdbc.update("INSERT INTO payments (id, trip_id, amount_minor, status, idempotency_key) "
              + "VALUES (?, NULL, 50000, 'CREATED', ?)", paymentId, "saga-" + sagaId);
      jdbc.update("UPDATE booking_sagas SET payment_id=? WHERE id=?", paymentId, sagaId);
      payments.authorize(paymentId, "saga-" + sagaId);
      done.add("AUTHORIZE_PAYMENT");
      audit(sagaId, "AUTHORIZE_PAYMENT", "FORWARD", "OK", paymentId.toString());

      // ---- step 3: confirm trip (transition DRIVER_ASSIGNED) ----
      if ("CONFIRM_TRIP".equals(failAtStep)) throw new SagaStepFailure("chaos: confirm");
      tripId = UUID.randomUUID();
      jdbc.update("INSERT INTO trips (id, rider_id, driver_id, pickup_lat, pickup_lng, "
              + "dropoff_lat, dropoff_lng, vehicle_type, status) "
              + "VALUES (?, ?, ?, 12.96, 77.60, 13.01, 77.62, 'SEDAN', 'MATCHING')",
          tripId, riderId, driverId);
      transit.transit(tripId, TripStatus.DRIVER_ASSIGNED, "saga", "saga-" + sagaId);
      jdbc.update("UPDATE booking_sagas SET trip_id=? WHERE id=?", tripId, sagaId);
      done.add("CONFIRM_TRIP");
      audit(sagaId, "CONFIRM_TRIP", "FORWARD", "OK", tripId.toString());

      jdbc.update("UPDATE booking_sagas SET state='COMPLETED', completed_steps=?, trip_id=?, "
          + "payment_id=? WHERE id=?", done.toArray(new String[0]), tripId, paymentId, sagaId);
      return Map.of("saga_id", sagaId.toString(), "state", "COMPLETED",
          "trip_id", tripId.toString(), "payment_id", paymentId.toString());

    } catch (Exception forwardError) {
      audit(sagaId, currentStep(forwardError), "FORWARD", "FAILED",
          String.valueOf(forwardError.getMessage()));
      jdbc.update("UPDATE booking_sagas SET state='COMPENSATING' WHERE id=?", sagaId);
      // ---- compensations in REVERSE order of completion ----
      for (int i = done.size() - 1; i >= 0; i--) {
        String step = done.get(i);
        try {
          compensate(step, sagaId, driverId, paymentId, tripId, failCompensationAt);
          audit(sagaId, step, "COMPENSATE", "OK", null);
        } catch (Exception compError) {
          audit(sagaId, step, "COMPENSATE", "FAILED", compError.getMessage());
          jdbc.update("INSERT INTO compensation_dlq (id, saga_id, step, error) "
                  + "VALUES (?, ?, ?, ?)",
              UUID.randomUUID(), sagaId, step,
              abbrev(String.valueOf(compError.getMessage())));
          jdbc.update("UPDATE booking_sagas SET state='FAILED_PARKED' WHERE id=?", sagaId);
          return Map.of("saga_id", sagaId.toString(), "state", "FAILED_PARKED",
              "parked_step", step);
        }
      }
      jdbc.update("UPDATE booking_sagas SET state='COMPENSATED', completed_steps='{}' WHERE id=?",
          sagaId);
      return Map.of("saga_id", sagaId.toString(), "state", "COMPENSATED",
          "reason", String.valueOf(forwardError.getMessage()));
    }
  }

  private void compensate(String step, UUID sagaId,
      UUID driverId, UUID paymentId, UUID tripId, String failCompensationAt)
      throws SagaStepFailure {
    if (step.equals(failCompensationAt)) throw new SagaStepFailure("chaos: compensation " + step);
    switch (step) {
      case "CONFIRM_TRIP" -> { if (tripId != null) {
        transit.transit(tripId, TripStatus.CANCELLED_DRIVER, "saga", "comp-" + sagaId); } }
      case "AUTHORIZE_PAYMENT" -> { if (paymentId != null && !"FAILED".equals(
          jdbc.queryForObject("SELECT status FROM payments WHERE id=?", String.class, paymentId))) {
        jdbc.update("UPDATE payments SET status='FAILED', updated_at=now() WHERE id=?", paymentId); } }
      case "RESERVE_DRIVER" -> { if (driverId != null) {
        jdbc.update("UPDATE drivers SET status='AVAILABLE' WHERE id=?", driverId); } }
      default -> throw new SagaStepFailure("unknown compensation step " + step);
    }
  }

  private void audit(UUID sagaId, String step, String phase, String outcome, String detail) {
    jdbc.update("INSERT INTO saga_transitions (id, saga_id, step, phase, outcome, detail) "
        + "VALUES (?, ?, ?, ?, ?, ?)", UUID.randomUUID(), sagaId, step, phase, outcome,
        abbrev(detail));
  }

  private static String abbrev(String s) {
    if (s == null) return null;
    return s.length() > 380 ? s.substring(0, 380) : s;
  }

  private String currentStep(Exception e) {
    if (e instanceof SagaStepFailure s) return s.getMessage().replace("chaos: ", "").toUpperCase();
    return "UNKNOWN";
  }

  public static class SagaStepFailure extends RuntimeException {
    public SagaStepFailure(String m) { super(m); }
  }
}
