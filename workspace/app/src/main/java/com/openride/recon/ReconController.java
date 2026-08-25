package com.openride.recon;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/recon")
public class ReconController {

  private final ReconEngine engine;
  private final JdbcTemplate jdbc;

  public ReconController(ReconEngine engine, JdbcTemplate jdbc) {
    this.engine = engine;
    this.jdbc = jdbc;
  }

  @PostMapping("/ingest")
  public Map<String, Object> ingest(
      @RequestParam(defaultValue = "/tmp/recon/psp-report.jsonl") String pspFile,
      @RequestParam(defaultValue = "/tmp/recon/bank-statement.jsonl") String bankFile)
      throws IOException {
    var r = engine.ingest(Path.of(pspFile), Path.of(bankFile));
    return Map.of("matched", r.matched(), "missing_internal", r.missingInternal(),
        "missing_external", r.missingExternal(), "amount_mismatch", r.amountMismatch(),
        "status_mismatch", r.statusMismatch());
  }

  @GetMapping("/breaks")
  public List<Map<String, Object>> breaks(
      @RequestParam(required = false) String classification) {
    if (classification == null || classification.isBlank()) {
      return jdbc.queryForList("SELECT * FROM recon_breaks ORDER BY created_at DESC");
    }
    return jdbc.queryForList("SELECT * FROM recon_breaks WHERE classification=? "
        + "ORDER BY created_at DESC", classification);
  }
}
