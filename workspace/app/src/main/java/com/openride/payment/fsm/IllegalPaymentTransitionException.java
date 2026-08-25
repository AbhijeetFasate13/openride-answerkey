package com.openride.payment.fsm;

/** Guide-050 law for money: an edge not in the contract is refused. */
public class IllegalPaymentTransitionException extends RuntimeException {
  public IllegalPaymentTransitionException(PaymentStatus from, PaymentStatus to) {
    super("illegal payment transition " + from + " -> " + to);
  }
}
