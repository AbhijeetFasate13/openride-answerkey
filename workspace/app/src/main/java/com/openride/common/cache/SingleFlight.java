package com.openride.common.cache;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

@Component
public class SingleFlight {

  private record Slot(Object value, Throwable error) {}

  private final Map<String, CompletableFuture<Slot>> inFlight = new ConcurrentHashMap<>();

  @SuppressWarnings("unchecked")
  public <T> T run(String key, Supplier<T> loader) {
    CompletableFuture<Slot> mine = new CompletableFuture<>();
    var existing = inFlight.putIfAbsent(key, mine);

    if (existing != null) {
      Slot joined = existing.join();
      if (joined.error() != null) {
        throw asRuntime(joined.error());
      }
      return (T) joined.value();
    }

    T value = null;
    Throwable error = null;
    try {
      value = loader.get();
    } catch (Throwable t) {
      error = t;
    }
    mine.complete(new Slot(value, error));
    inFlight.remove(key, mine);
    if (error != null) {
      throw asRuntime(error);
    }
    return value;
  }

  private static RuntimeException asRuntime(Throwable t) {
    return t instanceof RuntimeException re ? re : new IllegalStateException(t);
  }
}
