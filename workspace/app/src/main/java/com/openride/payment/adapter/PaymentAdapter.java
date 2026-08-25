package com.openride.payment.adapter;

import java.util.UUID;

/** PSP adapter SPI (contract §3). Implementations MUST honor idempotencyKey:
 *  the same key returns the SAME outcome as the first attempt (M-2/M-3). */
public interface PaymentAdapter {
  String name();

  AuthResult authorize(UUID paymentId, long amountMinor, String idempotencyKey);

  CaptureResult capture(UUID paymentId, long amountMinor, String idempotencyKey);

  RefundResult refund(UUID paymentId, long amountMinor, String idempotencyKey);

  enum Kind { SUCCESS, TIMEOUT, DUPLICATE, UNKNOWN_STATE, REJECTED_5XX }

  record AuthResult(Kind kind, String pspRef, String detail) {}
  record CaptureResult(Kind kind, String pspRef, String detail) {}
  record RefundResult(Kind kind, String pspRef, String detail) {}
}
