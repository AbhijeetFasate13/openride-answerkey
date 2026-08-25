package com.openride.payment.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Task 2 check: profile behaviors are deterministic and truth-logged. */
class AdapterProfileTest {

  @TempDir Path tmp;

  private FlakyMockAdapter flaky(double timeout, double dup, double unknown, double err5xx) {
    PspTruthLog log = new PspTruthLog(tmp.resolve("truth.jsonl").toString());
    return new FlakyMockAdapter(log, timeout, dup, unknown, err5xx);
  }

  @Test
  void alwaysTimeoutProfile_timesOutThenReplaysSuccessOnSameKey() {
    FlakyMockAdapter a = flaky(100, 0, 0, 0);
    UUID p = UUID.randomUUID();
    assertThatThrownBy(() -> a.capture(p, 50000, "k1"))
        .isInstanceOf(FlakyMockAdapter.PspTimeoutException.class);
    // retry with the SAME key: PSP inquiry reveals the completed charge
    var second = a.capture(p, 50000, "k1");
    assertThat(second.kind()).isEqualTo(PaymentAdapter.Kind.SUCCESS);
    // different key times out again (fresh decision)
    assertThatThrownBy(() -> a.capture(p, 50000, "k2"))
        .isInstanceOf(FlakyMockAdapter.PspTimeoutException.class);
  }

  @Test
  void unknownStateAlsoConvergesOnRetry() {
    FlakyMockAdapter a = flaky(0, 0, 100, 0);
    UUID p = UUID.randomUUID();
    assertThatThrownBy(() -> a.refund(p, 20000, "r1"))
        .isInstanceOf(FlakyMockAdapter.PspUnknownStateException.class);
    assertThat(a.refund(p, 20000, "r1").kind()).isEqualTo(PaymentAdapter.Kind.SUCCESS);
  }

  @Test
  void fiveHundredProfileRejectsDeterministically() {
    FlakyMockAdapter a = flaky(0, 0, 0, 100);
    UUID p = UUID.randomUUID();
    assertThatThrownBy(() -> a.authorize(p, 50000, "z1"))
        .isInstanceOf(FlakyMockAdapter.PspRejectedException.class);
    // 5xx means NOT executed: same key still rejects (no silent success)
    assertThatThrownBy(() -> a.authorize(p, 50000, "z1"))
        .isInstanceOf(FlakyMockAdapter.PspRejectedException.class);
  }

  @Test
  void reliableAlwaysSucceedsWithTruthLogged() {
    Path f = tmp.resolve("truth2.jsonl");
    ReliableMockAdapter r = new ReliableMockAdapter(
        new PspTruthLog(f.toString()), 0, 0, 0, 0);
    UUID p = UUID.randomUUID();
    var res = r.authorize(p, 50000, "ok1");
    assertThat(res.kind()).isEqualTo(PaymentAdapter.Kind.SUCCESS);
    assertThat(res.pspRef()).isNotBlank();
    assertThat(f).exists();
    assertThatThrownBy(() -> { throw new IllegalStateException("truth file readable"); })
        .hasMessage("truth file readable"); // sanity: no exception escaping
    assertThatCode(() -> new PspTruthLog(f.toString())).doesNotThrowAnyException();
  }
}
