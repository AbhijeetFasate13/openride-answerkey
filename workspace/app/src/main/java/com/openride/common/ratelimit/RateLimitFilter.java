package com.openride.common.ratelimit;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(1)
public class RateLimitFilter extends OncePerRequestFilter {

  private static final Logger log = LoggerFactory.getLogger(RateLimitFilter.class);

  private final TokenBucketRateLimiter limiter;
  private final MeterRegistry meters;

  public RateLimitFilter(TokenBucketRateLimiter limiter, MeterRegistry meters) {
    this.limiter = limiter;
    this.meters = meters;
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    String p = request.getRequestURI();
    return p.equals("/healthz") || p.equals("/readyz") || p.startsWith("/dev/")
        || p.startsWith("/ws/")
        || p.startsWith("/actuator");
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {

    String apiKey = request.getHeader("X-Api-Key");
    String clientId =
        apiKey != null && !apiKey.isBlank()
            ? "key:" + apiKey
            : "ip:" + request.getRemoteAddr();

    var decision = limiter.consume(clientId);

    response.setHeader("X-RateLimit-Limit", String.valueOf(limiter.capacity()));
    response.setHeader("X-RateLimit-Remaining", String.valueOf(decision.remaining()));
    response.setHeader("X-RateLimit-Reset", String.valueOf(decision.resetSeconds()));

    if (!decision.allowed()) {
      meters.counter("ratelimit.rejected").increment();
      response.setStatus(429);
      response.setHeader("Retry-After", String.valueOf(Math.max(decision.resetSeconds(), 1)));
      response.setContentType("application/problem+json");
      response.getWriter().write(
          "{\"type\":\"about:blank\",\"title\":\"Too Many Requests\",\"status\":429,"
              + "\"detail\":\"rate limit exceeded\"}");
      return;
    }
    meters.counter("ratelimit.allowed").increment();
    chain.doFilter(request, response);
  }
}
