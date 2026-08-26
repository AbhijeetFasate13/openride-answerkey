package com.openride.resilience;

import jakarta.annotation.PreDestroy;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Bulkheads (contract §3): bounded pools per criticality — payments / dispatch /
 * analytics-consumer. {@code mode=shared} deliberately routes every pool name
 * onto ONE executor: that is the REPRODUCTION of the starvation cascade (task 5,
 * before-state). {@code split} is the fix. Mode flips at runtime so a single
 * boot can produce both halves of the before/after evidence (A-860).
 */
@Component
public class Bulkheads {

  public static final String PAYMENTS = "payments";
  public static final String DISPATCH = "dispatch";
  public static final String ANALYTICS = "analytics-consumer";

  private final ExecutorService payments;
  private final ExecutorService dispatch;
  private final ExecutorService analytics;
  private final ExecutorService shared;
  private final Object lock = new Object();
  private volatile boolean split;

  public Bulkheads(
      @Value("${resilience.bulkhead.mode:split}") String mode,
      @Value("${resilience.bulkhead.payments.threads:16}") int pThreads,
      @Value("${resilience.bulkhead.dispatch.threads:8}") int dThreads,
      @Value("${resilience.bulkhead.analytics-consumer.threads:4}") int aThreads,
      @Value("${resilience.bulkhead.shared.threads:16}") int sThreads,
      @Value("${resilience.bulkhead.queue-capacity:64}") int queue) {
    this.split = "split".equalsIgnoreCase(mode);
    payments = pool("bulkh-payments", pThreads, queue);
    dispatch = pool("bulkh-dispatch", dThreads, queue);
    analytics = pool("bulkh-analytics", aThreads, queue);
    shared = pool("bulkh-shared", sThreads, queue);
  }

  /** Resolve the executor a named compartment currently maps onto. */
  public ExecutorService pool(String name) {
    synchronized (lock) {
      ExecutorService target = !split ? shared : switch (name) {
        case PAYMENTS -> payments;
        case DISPATCH -> dispatch;
        default -> analytics;
      };
      return target;
    }
  }

  public void setMode(String mode) {
    synchronized (lock) {
      this.split = "split".equalsIgnoreCase(mode);
    }
  }

  public String mode() { return split ? "split" : "shared"; }

  private static ExecutorService pool(String prefix, int threads, int queueCap) {
    ThreadFactory tf = new ThreadFactory() {
      final AtomicInteger n = new AtomicInteger();
      @Override public Thread newThread(Runnable r) {
        Thread t = new Thread(r, prefix + "-" + n.incrementAndGet());
        t.setDaemon(true);
        return t;
      }
    };
    ThreadPoolExecutor ex = new ThreadPoolExecutor(threads, threads, 60,
        TimeUnit.SECONDS, new LinkedBlockingQueue<>(queueCap),
        tf, new ThreadPoolExecutor.AbortPolicy());   // rejection = capacity signal
    ex.allowCoreThreadTimeOut(true);
    return ex;
  }

  @PreDestroy void shutdownAll() {
    for (ExecutorService ex : java.util.List.of(payments, dispatch, analytics, shared)) {
      ex.shutdownNow();
    }
  }

  Map<String, ExecutorService> all() {
    return Map.of(PAYMENTS, payments, DISPATCH, dispatch, ANALYTICS, analytics, "shared", shared);
  }

  /** Live occupancy per backing pool (evidence/diagnostics). */
  public Map<String, Object> stats() {
    Map<String, Object> out = new java.util.LinkedHashMap<>();
    out.put("mode", mode());
    all().forEach((name, ex) -> {
      if (ex instanceof ThreadPoolExecutor tpe) {
        out.put(name, Map.of("active", tpe.getActiveCount(),
            "queued", tpe.getQueue().size(), "completed", tpe.getCompletedTaskCount()));
      }
    });
    return out;
  }
}
