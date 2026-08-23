package com.openride.realtime.ingest;

import com.openride.realtime.infra.LocationStore;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Writer loop(s): drain the bounded queue into Redis. Multiple writers are
 * safe because the Lua script enforces the monotonic-ts invariant atomically.
 */
@Component
public class IngestWriter {

  private final IngestQueue<IngestFrame> queue;
  private final LocationStore store;
  private final MeterRegistry registry;
  private final int writers;
  private final Timer ingestLatency;
  private final Timer redisWriteLatency;
  private ExecutorService executor;
  private volatile boolean running = true;

  public IngestWriter(IngestQueue<IngestFrame> queue, LocationStore store,
      MeterRegistry registry,
      @Value("${realtime.writers:4}") int writers) {
    this.queue = queue;
    this.store = store;
    this.registry = registry;
    this.writers = writers;
    this.ingestLatency = Timer.builder("ingest_latency_seconds")
        .description("frame parse-entry to readable-by-nearby")
        .register(registry);
    this.redisWriteLatency = Timer.builder("redis_write_latency_seconds")
        .register(registry);
  }

  @PostConstruct
  void start() {
    executor = Executors.newFixedThreadPool(writers, Thread.ofVirtual().factory());
    for (int i = 0; i < writers; i++) {
      executor.submit(this::drainLoop);
    }
  }

  private void drainLoop() {
    List<IngestFrame> batch = new ArrayList<>(256);
    while (running) {
      try {
        IngestFrame first = queue.pollFirst();
        if (first == null) {
          Thread.sleep(1);
          continue;
        }
        batch.add(first);
        queue.drainInto(batch, 256);
        flush(batch);
        batch.clear();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
      } catch (Exception e) {
        // Redis down: frames stay dropped (location is droppable by design);
        // fail-closed behavior is exercised by the Redis-kill drill.
        registry.counter("location_frames_dropped_total", "reason", "redis_error")
            .increment(batch.size());
        batch.clear();
      }
    }
  }

  private void flush(List<IngestFrame> batch) {
    for (IngestFrame f : batch) {
      long t0 = System.nanoTime();
      store.writeLocation(f.driverId(), f.lat(), f.lng(), f.ts(), null, null);
      redisWriteLatency.record(System.nanoTime() - t0, TimeUnit.NANOSECONDS);
      ingestLatency.record(System.nanoTime() - f.entryNanos(), TimeUnit.NANOSECONDS);
    }
  }

  @PreDestroy
  void stop() {
    running = false;
    if (executor != null) {
      executor.shutdownNow();
    }
  }
}
