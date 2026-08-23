package com.openride.realtime.ingest;

import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Bounded ingest queue with the contracted drop policy: when full, OLDEST
 * location frames are evicted to admit newer ones (newest wins, oldest shed).
 * Availability flips never enter this queue — they take the dedicated flip
 * lane (see AvailabilityService), so they can never be dropped here.
 */
public final class IngestQueue<T> implements Iterable<T> {

  /** evicted is the OLDEST element shed to admit the new one (null if none). */
  public record OfferResult(Object evicted) {}

  private final ArrayDeque<T> deque;
  private final int capacity;
  private final ReentrantLock lock = new ReentrantLock();
  private final AtomicLong dropped = new AtomicLong();

  public IngestQueue(int capacity) {
    this.capacity = capacity;
    this.deque = new ArrayDeque<>(capacity);
  }

  /** Inserts at tail; if full, evicts and returns the OLDEST element. */
  public OfferResult offerLast(T item) {
    lock.lock();
    try {
      T evicted = null;
      if (deque.size() >= capacity) {
        evicted = deque.pollFirst();
      }
      deque.addLast(item);
      if (evicted != null) dropped.incrementAndGet();
      return new OfferResult(evicted);
    } finally {
      lock.unlock();
    }
  }

  public T pollFirst() {
    lock.lock();
    try {
      return deque.pollFirst();
    } finally {
      lock.unlock();
    }
  }

  /** Drains up to {@code max} elements into {@code out} (best-effort, non-blocking). */
  public void drainInto(List<T> out, int max) {
    lock.lock();
    try {
      while (out.size() < max) {
        T t = deque.pollFirst();
        if (t == null) return;
        out.add(t);
      }
    } finally {
      lock.unlock();
    }
  }

  public int size() {
    lock.lock();
    try {
      return deque.size();
    } finally {
      lock.unlock();
    }
  }

  public long droppedTotal() {
    return dropped.get();
  }

  @Override
  public Iterator<T> iterator() {
    throw new UnsupportedOperationException("drain via pollFirst/drainInto only");
  }
}
