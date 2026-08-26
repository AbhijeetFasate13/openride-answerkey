package com.openride.resilience;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Load shedding + deadline propagation at the edge (contract §3). Priority
 * classes: P0 payments/trip-lifecycle, P1 dispatch/nearby, P2
 * notifications/analytics. Under saturation P2 sheds first (503 + Retry-After),
 * then P1; P0 only when literally zero capacity remains. Control-plane and
 * health routes are tracked but never shed (they must stay answerable DURING
 * storms — including our own park/loadtest probes).
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class SheddingFilter extends OncePerRequestFilter {

  enum Priority { EXEMPT, P0, P1, P2 }

  public int inflightNow() { return inflight.get(); }

  private final AtomicInteger inflight = new AtomicInteger();
  private final MeterRegistry registry;
  private final int softCap;
  private final int hardCap;
  private final int absoluteCap;
  private final int retryAfterSeconds;
  private final long defaultBudgetMs;

  public SheddingFilter(MeterRegistry registry,
      @Value("${resilience.deadline.default-ms:10000}") long defaultBudgetMs,
      @Value("${resilience.shedding.soft-cap:48}") int softCap,
      @Value("${resilience.shedding.hard-cap:64}") int hardCap,
      @Value("${resilience.shedding.absolute-cap:80}") int absoluteCap,
      @Value("${resilience.shedding.retry-after-s:2}") int retryAfterSeconds) {
    this.registry = registry;
    this.softCap = softCap;
    this.hardCap = hardCap;
    this.absoluteCap = absoluteCap;
    this.retryAfterSeconds = retryAfterSeconds;
    this.defaultBudgetMs = defaultBudgetMs;
    io.micrometer.core.instrument.Gauge.builder("resilience_shedding_inflight",
            inflight, AtomicInteger::get).register(registry);
  }

  /** Never counted NOR shed: infrastructure/control plane. */
  static boolean untracked(String path) {
    return path.startsWith("/actuator") || path.startsWith("/internal")
        || path.startsWith("/healthz") || path.startsWith("/readyz")
        || path.startsWith("/dev/");
  }

  /** Counted toward saturation but NEVER shed — load-test instruments must
   *  occupy real capacity while staying immune to the mechanism under test. */
  static boolean trackedButUnshed(String path) {
    return path.startsWith("/api/v1/loadtest/");
  }

  static Priority priorityOf(String path) {
    if (untracked(path) || trackedButUnshed(path)) {
      return Priority.EXEMPT;
    }
    if (path.startsWith("/api/v1/payments") || path.startsWith("/api/v1/trips")
        || path.startsWith("/api/v1/trip-requests") || path.startsWith("/api/v1/bookings")) {
      return Priority.P0;
    }
    if (path.startsWith("/api/v1/drivers/nearby")
        || (path.startsWith("/api/v1/drivers/") && path.endsWith("/offer-response"))) {
      return Priority.P1;
    }
    return Priority.P2;                              // recon, webhooks console, users, …
  }

  @Override
  protected void doFilterInternal(jakarta.servlet.http.HttpServletRequest req,
      jakarta.servlet.http.HttpServletResponse res, FilterChain chain)
      throws ServletException, IOException {

    String path = req.getRequestURI();
    Long hdr = parseDeadline(req);
    // A-857: no propagated header ⇒ the edge MINTS a fresh default budget.
    Deadline.set(hdr != null ? hdr : System.currentTimeMillis() + defaultBudgetMs);
    if (untracked(path)) {                            // invisible to shedding
      try { chain.doFilter(req, res); } finally { Deadline.clear(); }
      return;
    }
    inflight.incrementAndGet();
    try {
      int total = inflight.get();                     // includes THIS request
      Priority p = priorityOf(path);
      // EXEMPT is shed-PROOF at every level (control plane survives overload);
      // loadtest instruments are counted but equally immune (they carry the test).
      boolean shed = switch (p) {
          case EXEMPT -> false;
          case P0 -> total > absoluteCap;
          case P1 -> total > hardCap;
          case P2 -> total > softCap;
      };
      if (shed) {
        counter("resilience_shedded", p).increment();
        res.setStatus(HttpStatus.SERVICE_UNAVAILABLE.value());
        res.setHeader("Retry-After", String.valueOf(retryAfterSeconds));
        res.setHeader("X-Shedded", "true");
        res.setContentType("application/json");
        res.getWriter().write(
            "{\"error\":\"shed\",\"priority\":\"" + p.name()
                + "\",\"inflight\":" + total + "}");
        return;
      }
      chain.doFilter(req, res);
    } finally {
      inflight.decrementAndGet();
      Deadline.clear();
    }
  }

  private static Long parseDeadline(jakarta.servlet.http.HttpServletRequest req) {
    String h = req.getHeader(Deadline.HEADER);
    if (h == null || h.isBlank()) return null;
    try { return Long.parseLong(h.trim()); } catch (NumberFormatException e) { return null; }
  }

  private Counter counter(String name, Priority p) {
    return Counter.builder(name).tag("priority", p.name()).register(registry);
  }
}
