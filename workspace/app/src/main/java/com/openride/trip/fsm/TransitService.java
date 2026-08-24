package com.openride.trip.fsm;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class TransitService {

  private final JdbcTemplate jdbc;
  private final TransactionTemplate tx;
  private final long txPauseMs;
  private final IntentExecutor intents;

  public TransitService(JdbcTemplate jdbc, TransactionTemplate tx,
      @Value("${fsm.tx-pause-ms:0}") long txPauseMs, IntentExecutor intents) {
    this.jdbc = jdbc;
    this.tx = tx;
    this.txPauseMs = txPauseMs;
    this.intents = intents;
  }

  /** Contracted FSM-edge -> event mapping (guide 060 §3 topics table). */
  static String eventFor(TripStatus target) {
    return switch (target) {
      case DRIVER_ASSIGNED -> "trip.driver_assigned";
      case TRIP_STARTED -> "trip.started";
      case TRIP_COMPLETED -> "trip.completed";
      case CANCELLED_RIDER, CANCELLED_DRIVER -> "trip.cancelled";
      case EXPIRED -> "trip.expired";
      default -> null;
    };
  }

  public boolean transit(UUID tripId, TripStatus target, String actor, String key) {
    return transitFull(tripId, target, actor, key, null, null, null, null);
  }

  public boolean transit(UUID tripId, TripStatus target, String actor, String key,
      Runnable inTxAfterWrite) {
    return transitFull(tripId, target, actor, key, inTxAfterWrite, null, null, null);
  }

  public boolean transitGuarded(UUID tripId, TripStatus target, UUID driverId, String actor,
      String key, String guardSql, Object... guardArgs) {
    return transitFull(tripId, target, actor, key, null, driverId, guardSql, guardArgs);
  }

  private boolean transitFull(UUID tripId, TripStatus target, String actor, String key,
      Runnable inTxAfterWrite, UUID driverId, String guardSql, Object[] guardArgs) {
    Boolean ok = tx.execute(status -> {
      List<String> cur = jdbc.queryForList(
          "SELECT status FROM trips WHERE id = ? FOR UPDATE", String.class, tripId);
      if (cur.isEmpty()) throw new TripNotFoundException(tripId);
      TripStatus from;
      try {
        from = TripStatus.valueOf(cur.get(0));
      } catch (IllegalArgumentException e) {
        throw new IllegalTransitionException(null, target);
      }
      if (!TripStatus.isLegal(from, target)) throw new IllegalTransitionException(from, target);

      StringBuilder sql = new StringBuilder("UPDATE trips SET status = ?");
      List<Object> args = new ArrayList<>();
      args.add(target.name());
      if (target == TripStatus.DRIVER_ASSIGNED && driverId != null) {
        sql.append(", driver_id = ?, assigned_at = now()");
        args.add(driverId);
      }
      if (from == TripStatus.MATCHING && target != TripStatus.MATCHING) {
        sql.append(", offered_driver_id = NULL, offer_expires_at = NULL");
      }
      sql.append(" WHERE id = ?");
      args.add(tripId);
      if (guardSql != null) {
        sql.append(" AND ").append(guardSql);
        for (Object g : guardArgs) args.add(g);
      }
      if (jdbc.update(sql.toString(), args.toArray()) != 1) {
        status.setRollbackOnly();
        return false;
      }
      jdbc.update(
          "INSERT INTO trip_transitions (trip_id, from_status, to_status, actor, idempotency_key) "
              + "VALUES (?, ?, ?, ?, ?)",
          tripId, from.name(), target.name(), actor, key);
      String event = eventFor(target);
      if (event != null) {
        intents.record(tripId, "PUBLISH_TRIP_EVENT",
            "{\"event_type\":\"" + event + "\",\"aggregate_id\":\"trip_" + tripId + "\"}",
            "publish:" + key + ":" + target);
      }
      if (inTxAfterWrite != null) inTxAfterWrite.run();
      if (txPauseMs > 0) {
        try {
          Thread.sleep(txPauseMs);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      }
      return true;
    });
    if (Boolean.TRUE.equals(ok) && eventFor(target) != null
        && org.springframework.transaction.support.TransactionSynchronizationManager
            .isSynchronizationActive()) {
      org.springframework.transaction.support.TransactionSynchronizationManager
          .registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization() {
            @Override
            public void afterCommit() {
              intents.executePendingForTrip(tripId);
            }
          });
    }
    return Boolean.TRUE.equals(ok);
  }
}
