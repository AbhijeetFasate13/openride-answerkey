package com.openride.trip.fsm;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class IdempotencyStore {

  public enum Begin { INSERTED, DONE, RUNNING }

  public record Stored(int status, String body) {}

  private final JdbcTemplate jdbc;

  public IdempotencyStore(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public Begin begin(String key, String requestHash) {
    int inserted = jdbc.update(
        "INSERT INTO idempotency_keys (key, request_hash) VALUES (?, ?) "
            + "ON CONFLICT (key) DO NOTHING",
        key, requestHash);
    if (inserted == 1) return Begin.INSERTED;
    Map<String, Object> row;
    try {
      row = jdbc.queryForMap(
          "SELECT request_hash, response_status, response_body, status "
              + "FROM idempotency_keys WHERE key = ? FOR UPDATE",
          key);
    } catch (EmptyResultDataAccessException e) {
      return Begin.RUNNING;
    }
    if (!requestHash.equals(row.get("request_hash"))) {
      throw new IdempotencyMismatchException(key);
    }
    if ("DONE".equals(row.get("status"))) {
      return Begin.DONE;
    }
    return Begin.RUNNING;
  }

  public void completeInTx(String key, int responseStatus, String responseBody) {
    jdbc.update(
        "UPDATE idempotency_keys SET response_status = ?, response_body = ?, status = 'DONE' "
            + "WHERE key = ?",
        responseStatus, responseBody, key);
  }

  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public void completeFresh(String key, int responseStatus, String responseBody) {
    completeInTx(key, responseStatus, responseBody);
  }

  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public void fail(String key) {
    jdbc.update("DELETE FROM idempotency_keys WHERE key = ? AND status = 'RUNNING'", key);
  }

  public Optional<Stored> stored(String key) {
    List<Stored> rows = jdbc.query(
        "SELECT response_status, response_body FROM idempotency_keys "
            + "WHERE key = ? AND status = 'DONE'",
        (rs, i) -> new Stored(rs.getInt(1), rs.getString(2)), key);
    return rows.stream().findFirst();
  }

  public Optional<Stored> awaitDone(String key, Duration timeout) {
    long deadline = System.nanoTime() + timeout.toNanos();
    while (System.nanoTime() < deadline) {
      Optional<Stored> s = stored(key);
      if (s.isPresent()) return s;
      try {
        Thread.sleep(50);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return Optional.empty();
      }
    }
    return Optional.empty();
  }
}
