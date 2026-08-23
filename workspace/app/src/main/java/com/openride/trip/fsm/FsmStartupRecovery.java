package com.openride.trip.fsm;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class FsmStartupRecovery implements ApplicationRunner {

  private final IntentExecutor intents;
  private final JdbcTemplate jdbc;

  public FsmStartupRecovery(IntentExecutor intents, JdbcTemplate jdbc) {
    this.intents = intents;
    this.jdbc = jdbc;
  }

  @Override
  public void run(ApplicationArguments args) {
    try {
      int recovered = intents.recoverAll();
      if (recovered > 0) {
        System.out.println("[fsm-recovery] re-drove " + recovered + " pending intent(s)");
      }
    } catch (RuntimeException e) {
      System.out.println(
          "[fsm-recovery] skipped: database unavailable (" + e.getClass().getSimpleName()
              + "); intents stay durable, recovery retried on next restart");
    }
    try {
      jdbc.update(
          "DELETE FROM idempotency_keys WHERE status = 'RUNNING' "
              + "AND created_at < now() - interval '10 minutes'");
    } catch (RuntimeException e) {
      System.out.println("[fsm-recovery] latch cleanup skipped (db unavailable)");
    }
  }
}
