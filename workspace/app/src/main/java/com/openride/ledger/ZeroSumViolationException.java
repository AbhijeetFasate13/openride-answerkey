package com.openride.ledger;

/** Contract M-1: sum(D) must equal sum(C) per txn — enforced in-tx. */
public class ZeroSumViolationException extends RuntimeException {
  public ZeroSumViolationException(String ref, long d, long c) {
    super("zero-sum violation on txn " + ref + ": D=" + d + " C=" + c);
  }
}
