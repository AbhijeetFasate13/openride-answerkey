package com.openride.resilience;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Bounds how long a dependency may steal from us: run on the named bulkhead
 * pool, wait at most min(opBudget, remaining parent deadline), then cancel
 * WITH interrupt and fail with a retryable client-timeout.
 */
public final class TimeoutExecutor {

  public <T> T call(ExecutorService pool, String op, long budgetMs, Callable<T> work) {
    long effective = Math.min(budgetMs, Deadline.remainingMillis());
    if (effective <= 0) {
      // Parent deadline gone — starting the call cannot help. NOT retryable.
      throw new DeadlineExceededException(op);
    }
    long t0 = System.currentTimeMillis();
    Future<T> f = null;
    try {
      f = pool.submit(work);
      return f.get(effective, TimeUnit.MILLISECONDS);
    } catch (TimeoutException te) {
      if (f != null) f.cancel(true);                 // free the bulkhead worker
      throw new PspCallTimeoutException(op, System.currentTimeMillis() - t0);
    } catch (InterruptedException ie) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("call interrupted", ie);
    } catch (ExecutionException ee) {
      Throwable c = ee.getCause();
      if (c instanceof RuntimeException re) throw re;
      throw new IllegalStateException(c);
    } catch (RejectedExecutionException full) {
      throw new PoolSaturatedException("bulkhead queue rejected " + op);
    }
  }

  /** Parent budget exhausted before the hop even started. */
  public static class DeadlineExceededException extends RuntimeException {
    public DeadlineExceededException(String op) {
      super("propagated deadline exhausted before " + op);
    }
  }
}
