package com.openride.common.events;

import jakarta.annotation.PreDestroy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Fault injector (guide 070 task 3, A-704): arms kill points at process
 * boundaries; when an armed point is crossed for the configured occurrence,
 * the JVM HALTS ITSELF (SIGKILL-equivalent from the inside) after dropping a
 * marker file so the drill harness can attribute the death. Serves every
 * later guide's kill drills too.
 *
 * Arm via system properties (drill script sets them per boot):
 *   -Dfsi.kill-points=post-ack-pre-mark,post-claim-pre-publish
 *   -Dfsi.kill-after=7        (halt at the 7th armed-boundary crossing)
 */
@Component
public class FaultInjector {

  private static final Logger log = LoggerFactory.getLogger(FaultInjector.class);

  private final List<String> armedPoints;
  private final int killAfter;
  private final Path markerDir;
  private int crossings = 0;
  private volatile boolean halted = false;

  private final long graceUntilNanos;

  public FaultInjector(@Value("${fsi.kill-points:}") String points,
      @Value("${fsi.kill-after:0}") int killAfter,
      @Value("${fsi.marker-dir:/tmp/fsi}") String markerDir,
      @Value("${fsi.grace-ms:0}") long graceMs) {
    this.armedPoints = points.isBlank()
        ? List.of()
        : List.of(points.split(","));
    this.killAfter = killAfter;
    this.markerDir = Path.of(markerDir);
    // boundaries crossed during startup don't count until the app is serving
    this.graceUntilNanos = System.nanoTime() + graceMs * 1_000_000;
    log.info("[fsi] armed points={} killAfter={} graceMs={}", armedPoints, killAfter, graceMs);
  }

  /** Call at every process boundary worth killing on. Never throws. */
  public void boundary(String name) {
    if (!armedPoints.contains(name) || halted || killAfter <= 0
        || System.nanoTime() < graceUntilNanos) {
      return;
    }
    synchronized (this) {
      crossings++;
      if (crossings % 10 == 0 || crossings == 1) {
        log.info("[fsi] boundary {} crossing #{} (killAfter={})", name, crossings, killAfter);
      }
      if (crossings == killAfter) {
        halted = true;
        try {
          Files.createDirectories(markerDir);
          Files.writeString(markerDir.resolve("halted-" + name + "-" + System.nanoTime()),
              String.valueOf(ProcessHandle.current().pid()));
        } catch (Exception ignored) {
          // marker is best-effort attribution; the halt itself is the point
        }
        log.error("[fsi] FAULT INJECTION: halting at boundary {} (occurrence {})", name,
            crossings);
        Runtime.getRuntime().halt(67);
      }
    }
  }

  @PreDestroy
  void noop() {
    // nothing — halt bypasses shutdown hooks by design
  }
}
