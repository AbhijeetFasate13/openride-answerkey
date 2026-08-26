package com.openride.resilience.internal;

import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CountDownLatch;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Tracked-but-unsheddable occupancy instruments (guide 085 shedding ladder):
 * parked requests occupy REAL capacity while staying immune to shedding so
 * the mechanism can be observed deterministically.
 */
@RestController
@RequestMapping("/api/v1/loadtest")
@ConditionalOnProperty(value = "resilience.internal-enabled", havingValue = "true")
public class LoadTestParkController {

  private final Object lock = new Object();
  private boolean holding = true;

  /** Hold the calling request thread until unpark (ms = hard ceiling).
   *  First arrival arms the hold; a plain flag+monitor avoids the
   *  latch-swap race where late arrivals bind to a fresh latch. */
  @PostMapping("/park")
  public Map<String, Object> park(@RequestParam(defaultValue = "30000") long ms)
      throws InterruptedException {
    long deadline = System.currentTimeMillis() + ms;
    synchronized (lock) { holding = true; }
    while (true) {
      synchronized (lock) {
        if (!holding) return Map.of("parked_ms", ms);
        long left = deadline - System.currentTimeMillis();
        if (left <= 0) return Map.of("parked_ms", ms, "timed_out", true);
        lock.wait(Math.min(100, left));
      }
    }
  }

  /** Release every currently parked request thread immediately. */
  @PostMapping("/unpark")
  public Map<String, Object> unpark() {
    synchronized (lock) {
      holding = false;
      lock.notifyAll();
    }
    return Map.of("unparked", true);
  }
}
