package com.openride.observability;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Burn-rate math mirrors deploy/prometheus/alerts.yml (single source).
 * Alert drill gate: error storm pages, healthy/CPU-only never does.
 */
class SloBurnMathTest {

  private static final double AVAILABILITY_TARGET = 0.999;   // 99.9%
  private static final double PAYMENT_TARGET = 0.995;        // 99.5%

  @Test
  void errorStorm_fastBurnPages_withinItsWindow() {
    List<SloBurnMath.Window> storm = List.of(new SloBurnMath.Window(1.0, 60));
    assertThat(SloBurnMath.fastBurn(storm, AVAILABILITY_TARGET)).isTrue();
    assertThat(SloBurnMath.burnMultiple(1.0, AVAILABILITY_TARGET)).isCloseTo(1000.0, org.assertj.core.data.Offset.offset(0.001));
  }

  @Test
  void healthyTraffic_neverPages_evenUnderCpuStress() {
    List<SloBurnMath.Window> cpuStress = List.of(
        new SloBurnMath.Window(0.0, 60),
        new SloBurnMath.Window(0.0005, 60));
    assertThat(SloBurnMath.fastBurn(cpuStress, AVAILABILITY_TARGET)).isFalse();
    assertThat(SloBurnMath.slowBurn(cpuStress, AVAILABILITY_TARGET)).isFalse();
    assertThat(SloBurnMath.ticket(cpuStress, AVAILABILITY_TARGET)).isFalse();
  }

  @Test
  void slowBurn_sixHourWindow_pages_ticketWindow_onlyTickets() {
    List<SloBurnMath.Window> slow = List.of(new SloBurnMath.Window(0.0065, 360));
    assertThat(SloBurnMath.slowBurn(slow, AVAILABILITY_TARGET)).isTrue();
    List<SloBurnMath.Window> ticketOnly = List.of(new SloBurnMath.Window(0.0032, 1440));
    assertThat(SloBurnMath.ticket(ticketOnly, AVAILABILITY_TARGET)).isTrue();
    assertThat(SloBurnMath.fastBurn(ticketOnly, AVAILABILITY_TARGET)).isFalse();
  }

  @Test
  void paymentSlo_usesItsOwnTighterBudget() {
    assertThat(SloBurnMath.burnMultiple(0.02, PAYMENT_TARGET)).isCloseTo(4.0, org.assertj.core.data.Offset.offset(0.001));
    List<SloBurnMath.Window> w = List.of(new SloBurnMath.Window(0.031, 360));
    assertThat(SloBurnMath.slowBurn(w, PAYMENT_TARGET))
        .as("3.1% failure = 6.2x of the 0.5% budget ⇒ slow-burn page").isTrue();
  }

  @Test
  void alertRulesFile_isSymptomOnly() throws Exception {
    String rules = java.nio.file.Files.readString(
        java.nio.file.Path.of("..", "prometheus", "alerts.yml")).toLowerCase();
    for (String line : rules.split("\n")) {
      if (!line.contains("alert:")) continue;
      // every ALERT NAME must be symptom-based: no cause keywords in names
      for (String banned : new String[] {"cpu", "memory", "disk", "gc"}) {
        assertThat(line).as("cause-based alert name forbidden: %s", banned)
            .doesNotContain(banned);
      }
    }
    assertThat(rules).contains("14.4 * 0.001");
    assertThat(rules).contains("(6 * 0.001)");
  }
}
