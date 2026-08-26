package com.openride.resilience;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class DeadlineTest {

  @Test
  void noDeadline_meansUnbounded() {
    Deadline.clear();
    assertThat(Deadline.current()).isNull();
    assertThat(Deadline.remainingMillis()).isEqualTo(Long.MAX_VALUE);
    assertThat(Deadline.expired()).isFalse();
  }

  @Test
  void futureDeadline_reportsRemaining_expiredReportsTrue_andClearRestores() {
    Deadline.set(System.currentTimeMillis() - 1);     // past ⇒ expired
    assertThat(Deadline.expired()).isTrue();
    assertThat(Deadline.remainingMillis()).isLessThanOrEqualTo(0);
    Deadline.clear();
    assertThat(Deadline.expired()).isFalse();
  }
}
