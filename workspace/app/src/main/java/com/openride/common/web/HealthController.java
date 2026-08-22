package com.openride.common.web;

import com.openride.common.readiness.DatabaseReadiness;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HealthController {

  private static final Logger log = LoggerFactory.getLogger(HealthController.class);

  private final DatabaseReadiness databaseReadiness;

  public HealthController(DatabaseReadiness databaseReadiness) {
    this.databaseReadiness = databaseReadiness;
  }

  @GetMapping("/healthz")
  public ResponseEntity<String> healthz() {
    log.info("healthz probed");
    return ResponseEntity.ok("{\"status\":\"ok\"}");
  }

  @GetMapping("/readyz")
  public ResponseEntity<String> readyz() {
    if (databaseReadiness.isUp()) {
      return ResponseEntity.ok("{\"status\":\"ready\"}");
    }
    return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
        .body("{\"status\":\"unavailable\"}");
  }

  @PostMapping("/dev/sleep")
  public ResponseEntity<String> sleep(@RequestParam(defaultValue = "5000") long ms)
      throws InterruptedException {
    long bounded = Math.min(Math.max(ms, 0), 30_000);
    Thread.sleep(Duration.ofMillis(bounded));
    return ResponseEntity.ok("{\"slept_ms\":" + bounded + "}");
  }
}
