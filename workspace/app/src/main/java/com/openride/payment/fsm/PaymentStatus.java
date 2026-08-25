package com.openride.payment.fsm;

import java.util.Set;

/** Payment state machine — contract §3, guide 050 enforcement law. */
public enum PaymentStatus {
  CREATED, PROCESSING, AUTHORIZED, CAPTURED, CAPTURE_FAILED,
  SETTLED, REFUND_PENDING, REFUNDED, FAILED;

  private static final Set<PaymentStatus> TERMINAL = Set.of(FAILED, REFUNDED);

  static boolean isLegal(PaymentStatus from, PaymentStatus to) {
    return switch (from) {
      case CREATED -> to == PROCESSING || to == FAILED;
      case PROCESSING -> to == AUTHORIZED || to == FAILED;
      case AUTHORIZED -> to == CAPTURED || to == CAPTURE_FAILED;
      case CAPTURE_FAILED -> to == CAPTURED || to == FAILED;
      case CAPTURED -> to == SETTLED || to == REFUND_PENDING;
      case REFUND_PENDING -> to == REFUNDED;
      case SETTLED -> to == REFUND_PENDING;
      default -> false; // FAILED, REFUNDED terminal
    };
  }

  boolean isTerminal() { return TERMINAL.contains(this); }
}
