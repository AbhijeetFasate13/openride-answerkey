package com.openride.common.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;

class SingleFlightTest {

  @Test
  void jitterStaysWithinTenPercent() {
    var cache = new CommonRedisCache(null, null);
    for (int i = 0; i < 200; i++) {
      long ms = cache.withJitter(Duration.ofSeconds(300)).toMillis();
      assertThat(ms).isBetween(270_000L, 330_000L);
    }
  }

  @Test
  void thousandConcurrentMissesProduceExactlyOneLoad() throws Exception {
    var sf = new SingleFlight();
    int readers = 1000;
    CountDownLatch start = new CountDownLatch(1);
    List<Integer> loads = new CopyOnWriteArrayList<>();
    ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();

    List<CompletableFuture<String>> futures = new CopyOnWriteArrayList<>();
    String key = "k-" + UUID.randomUUID();
    for (int i = 0; i < readers; i++) {
      futures.add(
          CompletableFuture.supplyAsync(
              () -> {
                try {
                  start.await();
                } catch (InterruptedException ignored) {
                }
                return sf.run(
                    key,
                    () -> {
                      loads.add(1);
                      try {
                        Thread.sleep(1200);
                      } catch (InterruptedException ignored) {
                      }
                      return "value";
                    });
              },
              pool));
    }
    start.countDown();
    CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();

    assertThat(loads).hasSize(1);
    for (var f : futures) {
      assertThat(f.join()).isEqualTo("value");
    }
    pool.shutdownNow();
  }

  @Test
  void loaderExceptionPropagatesToAllWaiters() throws Exception {
    var sf = new SingleFlight();
    String key = "err-" + UUID.randomUUID();
    CountDownLatch start = new CountDownLatch(1);
    List<Integer> loads = new CopyOnWriteArrayList<>();
    List<Throwable> seen = new CopyOnWriteArrayList<>();
    ExecutorService pool = Executors.newFixedThreadPool(8);

    List<CompletableFuture<Void>> futures = new CopyOnWriteArrayList<>();
    for (int i = 0; i < 4; i++) {
      futures.add(
          CompletableFuture.runAsync(
              () -> {
                try {
                  start.await();
                } catch (InterruptedException ignored) {
                }
                try {
                  sf.run(
                      key,
                      () -> {
                        loads.add(1);
                        // F-060-07b: an instantly-throwing loader finishes before
                        // slower threads register, so a second flight is LEGAL.
                        // Hold the window open so all four genuinely overlap.
                        try {
                          Thread.sleep(250);
                        } catch (InterruptedException ignored) {
                        }
                        throw new IllegalStateException("db exploded");
                      });
                } catch (Throwable e) {
                  seen.add(e);
                }
              },
              pool));
    }
    start.countDown();
    CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();

    assertThat(loads).hasSize(1);
    assertThat(seen).hasSize(4);
    for (Throwable t : seen) {
      assertThat(t).isInstanceOf(IllegalStateException.class).hasMessageContaining("db exploded");
    }
    pool.shutdownNow();
  }
}
