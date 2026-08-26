package com.openride.payment.fsm;

import com.openride.common.events.Envelopes;
import com.openride.common.events.OutboxWriter;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Payment FSM transitions under guide-050 law: SELECT FOR UPDATE, legality
 * check, update, audit row — all inside the caller's transaction so ledger
 * writes (task 5) share fate with the state change.
 */
@Service
public class PaymentFsmService {

  private final JdbcTemplate jdbc;
  private final TransactionTemplate tx;
  private final OutboxWriter outbox;

  public PaymentFsmService(JdbcTemplate jdbc, TransactionTemplate tx, OutboxWriter outbox) {
    this.jdbc = jdbc;
    this.tx = tx;
    this.outbox = outbox;
  }

  public void transit(UUID paymentId, PaymentStatus target, String actor, String key) {
    tx.executeWithoutResult(status -> doTransit(paymentId, target, actor, key));
  }

  /** Runs in the CURRENT transaction — for capture/refund flows that also
   *  write ledger entries atomically. */
  public void doTransit(UUID paymentId, PaymentStatus target, String actor, String key) {
    String cur = jdbc.queryForObject(
        "SELECT status FROM payments WHERE id = ? FOR UPDATE", String.class, paymentId);
    PaymentStatus from = PaymentStatus.valueOf(cur);
    if (!PaymentStatus.isLegal(from, target)) {
      throw new IllegalPaymentTransitionException(from, target);
    }
    jdbc.update("UPDATE payments SET status = ?, updated_at = now() WHERE id = ?",
        target.name(), paymentId);
    if (target == PaymentStatus.CAPTURED) {
      jdbc.update("UPDATE payments SET captured_at = now() WHERE id = ?", paymentId);
    }
    jdbc.update("INSERT INTO payment_transitions (id, payment_id, from_status, to_status, actor, idempotency_key) "
            + "VALUES (?, ?, ?, ?, ?, ?)",
        UUID.randomUUID(), paymentId, from.name(), target.name(), actor, key);
    // Guide 090: payment lifecycle is a first-class fact stream (A-898).
    outbox.insert(Envelopes.create("payment." + target.name().toLowerCase(),
        "payment_" + paymentId, Map.of(
            "payment_id", paymentId.toString(),
            "from", from.name(), "to", target.name(),
            "amount_minor", amountOf(paymentId))), paymentId.toString());
  }

  private long amountOf(UUID paymentId) {
    Long a = jdbc.queryForObject(
        "SELECT amount_minor FROM payments WHERE id = ?", Long.class, paymentId);
    return a == null ? 0L : a;
  }

}
