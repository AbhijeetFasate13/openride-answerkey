package com.openride.settlement;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Daily settlement batches over CAPTURED payments: gross/fee/tax breakdown,
 * integer math only (tax = 18% of fee). Advances CAPTURED → SETTLED.
 */
@Service
public class SettlementJob {

  private final JdbcTemplate jdbc;

  public SettlementJob(JdbcTemplate jdbc) { this.jdbc = jdbc; }

  @Scheduled(fixedDelayString = "${settlement.sweep-ms:5000}")
  public void settle() {
    List<Map<String, Object>> due = jdbc.queryForList(
        "SELECT id, amount_minor FROM payments WHERE status='CAPTURED' AND captured_at::date = "
        + "CURRENT_DATE ORDER BY captured_at LIMIT 500");
    if (due.isEmpty()) return;
    UUID batch = UUID.randomUUID();
    jdbc.update("INSERT INTO settlement_batches (id, batch_date, total_gross, total_fee, "
        + "total_tax, payment_count) VALUES (?, CURRENT_DATE, 0, 0, 0, 0) "
        + "ON CONFLICT (batch_date) DO NOTHING", batch);
    UUID existing = jdbc.queryForObject("SELECT id FROM settlement_batches WHERE batch_date=CURRENT_DATE",
        UUID.class);
    long gross = 0, feeSum = 0, taxSum = 0;
    for (Map<String, Object> p : due) {
      long amount = ((Number) p.get("amount_minor")).longValue();
      long fee = (amount * 15 + 50) / 100;
      long tax = fee * 18 / 100;
      jdbc.update("INSERT INTO settlement_items (id, batch_id, payment_id, gross, fee, tax) "
          + "VALUES (?, ?, ?, ?, ?, ?)", UUID.randomUUID(), existing, p.get("id"), amount, fee, tax);
      jdbc.update("UPDATE payments SET status='SETTLED', updated_at=now() WHERE id=? AND status='CAPTURED'",
          p.get("id"));
      gross += amount; feeSum += fee; taxSum += tax;
    }
    jdbc.update("UPDATE settlement_batches SET total_gross=total_gross+?, total_fee=total_fee+?, "
        + "total_tax=total_tax+?, payment_count=payment_count+? WHERE id=?",
        gross, feeSum, taxSum, due.size(), existing);
  }
}
