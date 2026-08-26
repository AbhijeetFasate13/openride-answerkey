package com.openride.payment.adapter;

/**
 * Public seam for guide-085 resilience drills: runtime profile flips on mock
 * PSPs without exposing the package-private machinery.
 */
public interface TunablePsp {
  void applyKnobs(double timeoutPct, double duplicatePct,
      double unknownStatePct, double err5xxPct);
}
