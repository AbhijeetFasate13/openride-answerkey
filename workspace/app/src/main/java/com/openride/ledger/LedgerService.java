package com.openride.ledger;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Double-entry ledger writer. Zero-sum is enforced IN-TX by a check query
 * after the txn's entries are inserted; immutability by trigger (V7); and
 * proven continuously by the recon job (M-1).
 */
@Service
public class LedgerService {

  private final JdbcTemplate jdbc;
  private final TransactionTemplate tx; // noqa: kept for parity with other services

  public LedgerService(JdbcTemplate jdbc, TransactionTemplate tx) {
    this.jdbc = jdbc;
    this.tx = tx;
  }

  /**
   * Posts one zero-sum transaction atomically. Entries are alternating
   * {accountName, direction, amountMinor} triples.
   */
  public void post(String reference, Object... accountDirectionAmount) {
    if (accountDirectionAmount.length % 3 != 0 || accountDirectionAmount.length == 0) {
      throw new IllegalArgumentException("entries must be account,dir,amount triples");
    }
    // ATOMIC: either the whole txn lands balanced, or nothing does (M-1).
    tx.executeWithoutResult(status -> {
      UUID txnId = UUID.randomUUID();
      jdbc.update("INSERT INTO ledger_transactions (id, reference) VALUES (?, ?)",
          txnId, reference);
      long debits = 0, credits = 0;
      for (int i = 0; i < accountDirectionAmount.length; i += 3) {
        String account = String.valueOf(accountDirectionAmount[i]);
        String dir = String.valueOf(accountDirectionAmount[i + 1]);
        long amount = Long.parseLong(String.valueOf(accountDirectionAmount[i + 2]));
        if (!dir.equals("D") && !dir.equals("C")) {
          throw new IllegalArgumentException("direction must be D or C: " + dir);
        }
        UUID accountId = requireAccount(account);
        jdbc.update("INSERT INTO ledger_entries (id, txn_id, account_id, direction, amount_minor) "
                + "VALUES (?, ?, ?, ?, ?)", UUID.randomUUID(), txnId, accountId, dir, amount);
        if (dir.equals("D")) debits += amount; else credits += amount;
      }
      if (debits != credits) {
        throw new ZeroSumViolationException(reference, debits, credits);
      }
      // In-tx constraint-check query (contract): recompute from the table itself.
      Long sum = jdbc.queryForObject(
          "SELECT COALESCE(SUM(CASE WHEN direction='D' THEN amount_minor ELSE -amount_minor END),0) "
          + "FROM ledger_entries WHERE txn_id = ?", Long.class, txnId);
      if (sum == null || sum != 0L) {
        throw new ZeroSumViolationException(reference, sum == null ? -1 : sum, 0);
      }
    });
  }

  /** Balance with account-type-aware sign: ASSET/EXPENSE debit-positive,
   *  LIABILITY/REVENUE credit-positive (what an engineer expects to read). */
  public long balance(String accountName) {
    return jdbc.queryForObject(
        "SELECT COALESCE(SUM(CASE "
        + "WHEN (a.type IN ('ASSET','EXPENSE')) THEN CASE WHEN e.direction='D' THEN e.amount_minor ELSE -e.amount_minor END "
        + "ELSE CASE WHEN e.direction='C' THEN e.amount_minor ELSE -e.amount_minor END END),0) "
        + "FROM ledger_entries e JOIN ledger_accounts a ON a.id = e.account_id "
        + "WHERE a.name = ?", Long.class, accountName);
  }

  public boolean txnExists(String reference) {
    Boolean b = jdbc.queryForObject(
        "SELECT EXISTS(SELECT 1 FROM ledger_transactions WHERE reference = ?)",
        Boolean.class, reference);
    return Boolean.TRUE.equals(b);
  }

  private UUID requireAccount(String name) {
    return jdbc.queryForObject("SELECT id FROM ledger_accounts WHERE name = ?", UUID.class, name);
  }

}
