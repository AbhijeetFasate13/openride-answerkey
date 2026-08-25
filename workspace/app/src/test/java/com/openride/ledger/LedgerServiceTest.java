package com.openride.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import javax.sql.DataSource;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.postgresql.Driver;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

/** Task 4 checks: canonical capture/refund math, zero-sum enforcement,
 *  ledger immutability against direct tampering. */
class LedgerServiceTest {

  static final PostgreSQLContainer<?> PG =
      new PostgreSQLContainer<>("postgres:16-alpine");
  static JdbcTemplate JDBC;
  static LedgerService LEDGER;

  @BeforeAll
  static void up() {
    PG.start();
    DataSource ds = new SimpleDriverDataSource(new Driver(), PG.getJdbcUrl(),
        PG.getUsername(), PG.getPassword());
    Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
    JDBC = new JdbcTemplate(ds);
    LEDGER = new LedgerService(JDBC,
        new TransactionTemplate(new DataSourceTransactionManager(ds)));
  }

  @Test
  void canonicalCaptureMatchesContractNumbers() {
    // ₹500 fare = 50000 minor; fee 7500; driver 42500
    long amount = 50000, fee = (amount * 15 + 50) / 100;
    assertThat(fee).isEqualTo(7500);
    LEDGER.post("pay_t1:capture", "psp_clearing", "D", String.valueOf(amount),
        "driver_payable", "C", String.valueOf(amount - fee),
        "platform_revenue", "C", String.valueOf(fee));
    assertThat(delta("pay_t1:capture", "psp_clearing")).isEqualTo(50000);
    assertThat(delta("pay_t1:capture", "driver_payable")).isEqualTo(42500);
    assertThat(delta("pay_t1:capture", "platform_revenue")).isEqualTo(7500);
  }

  @Test
  void canonicalRefundMatchesContractNumbers() {
    // refund ₹200 (20000): DR revenue 3000, DR payable 17000, CR refund_clearing 20000
    long amount = 20000, fee = (amount * 15 + 50) / 100;
    assertThat(fee).isEqualTo(3000);
    LEDGER.post("pay_t2:refund", "platform_revenue", "D", String.valueOf(fee),
        "driver_payable", "D", String.valueOf(amount - fee),
        "refund_clearing", "C", String.valueOf(amount));
    assertThat(delta("pay_t2:refund", "refund_clearing")).isEqualTo(20000);
    // DR against REVENUE = revenue reduction (contract's exact entry)
    assertThat(delta("pay_t2:refund", "platform_revenue")).isEqualTo(-3000);
    assertThat(delta("pay_t2:refund", "driver_payable")).isEqualTo(-17000);
  }

  @Test
  void unbalancedTransactionIsRejectedAtomically() {
    int before = countEntries();
    assertThatThrownBy(() -> LEDGER.post("pay_bad:capture",
        "psp_clearing", "D", "1000", "platform_revenue", "C", "999"))
        .isInstanceOf(ZeroSumViolationException.class);
    assertThat(countEntries()).isEqualTo(before); // nothing persisted
    assertThat(LEDGER.txnExists("pay_bad:capture")).isFalse();
  }

  @Test
  void tamperAttemptsRejectedByImmutabilityTrigger() {
    LEDGER.post("pay_t3:capture", "psp_clearing", "D", "5000",
        "driver_payable", "C", "5000");
    UUID txn = JDBC.queryForObject(
        "SELECT id FROM ledger_transactions WHERE reference='pay_t3:capture'", UUID.class);
    assertThatThrownBy(() -> JDBC.update(
        "UPDATE ledger_entries SET amount_minor=1 WHERE txn_id=?", txn))
        .isInstanceOf(DataAccessException.class)
        .hasMessageContaining("immutable");
    assertThatThrownBy(() -> JDBC.update(
        "DELETE FROM ledger_entries WHERE txn_id=?", txn))
        .isInstanceOf(DataAccessException.class)
        .hasMessageContaining("immutable");
    // and the txn reference is UNIQUE — a second capture with same ref fails:
    assertThatThrownBy(() -> LEDGER.post("pay_t3:capture",
        "psp_clearing", "D", "5000", "driver_payable", "C", "5000"))
        .isInstanceOf(DataAccessException.class);
  }

  /** Signed movement of ONE txn on ONE account, type-aware. */
  long delta(String ref, String account) {
    return JDBC.queryForObject(
        "SELECT SUM(CASE WHEN (a.type IN ('ASSET','EXPENSE')) THEN "
        + "CASE WHEN e.direction='D' THEN e.amount_minor ELSE -e.amount_minor END ELSE "
        + "CASE WHEN e.direction='C' THEN e.amount_minor ELSE -e.amount_minor END END) "
        + "FROM ledger_entries e JOIN ledger_accounts a ON a.id=e.account_id "
        + "JOIN ledger_transactions t ON t.id=e.txn_id WHERE t.reference=? AND a.name=?",
        Long.class, ref, account);
  }

  int countEntries() {
    Integer n = JDBC.queryForObject("SELECT count(*) FROM ledger_entries", Integer.class);
    return n == null ? 0 : n;
  }

  @AfterAll
  static void down() { PG.stop(); }
}
