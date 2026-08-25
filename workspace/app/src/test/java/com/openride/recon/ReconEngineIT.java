package com.openride.recon;

import static org.assertj.core.api.Assertions.assertThat;

import com.openride.ledger.LedgerService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Task 9 check: honest files → all MATCHED; four seeded lies → four correct
 *  classifications (missing internal, missing external, amount off-by-2000,
 *  status conflict). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers(disabledWithoutDocker = true)
class ReconEngineIT {

  @Container
  static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

  @DynamicPropertySource
  static void props(DynamicPropertyRegistry r) {
    r.add("spring.datasource.url", postgres::getJdbcUrl);
    r.add("spring.datasource.username", postgres::getUsername);
    r.add("spring.datasource.password", postgres::getPassword);
    r.add("psp.mock.flaky.timeout-pct", () -> "0");
    r.add("psp.mock.flaky.error5xx-pct", () -> "0");
    r.add("settlement.sweep-ms", () -> "600000");
  }

  @Autowired ReconEngine engine;
  @Autowired LedgerService ledger;
  @Autowired JdbcTemplate jdbc;

  @BeforeEach
  void cleanBreaks() {
    jdbc.update("DELETE FROM recon_breaks");
  }

  List<String> captureFive() {
    List<String> refs = new java.util.ArrayList<>();
    for (int i = 0; i < 5; i++) {
      long amount = 50000 + i;
      String ref = "pay_" + UUID.randomUUID() + ":capture";
      ledger.post(ref,
          "psp_clearing", "D", String.valueOf(amount),
          "driver_payable", "C", String.valueOf(amount - feeOf(amount)),
          "platform_revenue", "C", String.valueOf(feeOf(amount)));
      refs.add(ref);
    }
    return refs;
  }

  static long feeOf(long a) { return (a * 15 + 50) / 100; }

  Map<String, Object> ingest(Path psp, Path bank) throws Exception {
    var r = engine.ingest(psp, bank);
    return Map.of("matched", r.matched(), "missing_internal", r.missingInternal(),
        "missing_external", r.missingExternal(), "amount_mismatch", r.amountMismatch(),
        "status_mismatch", r.statusMismatch());
  }

  @Test
  void honestFilesClassifyAllMatched() throws Exception {
    List<String> mine = captureFive();
    Path psp = Path.of("/tmp/recon-it/honest-psp.jsonl"), bank = Path.of("/tmp/recon-it/honest-bank.jsonl");
    engine.generateHonestFiles(psp, bank);
    ingest(psp, bank);
    for (String ref : mine) {
      String cls = jdbc.queryForObject(
          "SELECT classification FROM recon_breaks WHERE reference=?", String.class, ref);
      assertThat(cls).as("ref " + ref).isEqualTo("MATCHED");   // clean flow stays clean
    }
  }

  @Test
  void fourSeededLiesAreCaughtExactly() throws Exception {
    List<String> mine = captureFive();                       // deterministic carriers
    Path psp = Path.of("/tmp/recon-it/lie-psp.jsonl"), bank = Path.of("/tmp/recon-it/lie-bank.jsonl");
    engine.seedLies(mine.subList(0, 4), psp, bank);
    Map<String, Object> res = ingest(psp, bank);
    System.out.println("[RECON-LIES] " + res);
    assertThat(res.get("missing_internal")).isEqualTo(1);   // psp_only_ref_001
    assertThat(res.get("amount_mismatch")).isEqualTo(1);    // off by exactly 2000

    String c0 = cls(mine.get(0));                           // untouched carrier
    String c1 = cls(mine.get(1));                           // dropped from BANK file
    String c2 = cls(mine.get(2));                           // PSP amount bumped +2000
    String c3 = cls(mine.get(3));                           // BANK status swapped to FAILED
    assertThat(c1).isEqualTo("MISSING_EXTERNAL");
    assertThat(c2).isEqualTo("AMOUNT_MISMATCH");
    assertThat(c3).isEqualTo("STATUS_MISMATCH");
    Integer amt = jdbc.queryForObject(
        "SELECT external_amount - internal_amount FROM recon_breaks "
        + "WHERE reference=? AND classification='AMOUNT_MISMATCH'", Integer.class, mine.get(2));
    assertThat(Math.abs(amt)).isEqualTo(2000);              // the seeded lie, precisely
  }

  private String cls(String ref) {
    return jdbc.queryForObject(
        "SELECT classification FROM recon_breaks WHERE reference=?", String.class, ref);
  }
}
