package com.openride.recon;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Reconciliation engine: ingest PSP report + bank statement (JSONL:
 * {"reference","amount_minor","status"}), match against internal ledger by
 * reference, classify every reference into the contracted classes.
 */
@Service
public class ReconEngine {

  private final JdbcTemplate jdbc;

  public ReconEngine(JdbcTemplate jdbc) { this.jdbc = jdbc; }

  public record ExternalLine(String reference, long amountMinor, String status) {}

  public record IngestResult(int matched, int missingInternal, int missingExternal,
      int amountMismatch, int statusMismatch) {}

  /** Generate honest external files from current internal state. */
  public void generateHonestFiles(Path pspFile, Path bankFile) throws IOException {
    record Ref(String r, long a, String s) {}
    List<Ref> refs = jdbc.query(
        "SELECT t.reference r, COALESCE(SUM(CASE WHEN e.direction='D' THEN e.amount_minor "
        + "ELSE 0 END),0) a FROM ledger_transactions t "
        + "JOIN ledger_entries e ON e.txn_id=t.id WHERE t.reference LIKE 'pay_%' "
        + "GROUP BY t.reference",
        (rs, i) -> new Ref(rs.getString(1), rs.getLong(2), "CAPTURED"));
    Files.createDirectories(pspFile.toAbsolutePath().getParent());
    Files.createDirectories(bankFile.toAbsolutePath().getParent());
    StringBuilder psp = new StringBuilder(), bank = new StringBuilder();
    for (Ref ref : refs) {
      String line = "{\"reference\":\"" + ref.r() + "\",\"amount_minor\":" + ref.a()
          + ",\"status\":\"" + ref.s() + "\"}\n";
      psp.append(line);
      bank.append(line);
    }
    Files.writeString(pspFile, psp.toString());
    Files.writeString(bankFile, bank.toString());
  }

  /** Seed the four contracted lies onto the GIVEN references. */
  public void seedLies(List<String> refs, Path pspFile, Path bankFile) throws IOException {
    if (refs.size() < 4) throw new IllegalStateException("need ≥4 capture txns to seed lies");
    generateHonestFiles(pspFile, bankFile);
    // lie 1: MISSING_INTERNAL — present in PSP file only
    Files.writeString(pspFile,
        "{\"reference\":\"psp_only_ref_001\",\"amount_minor\":123456,\"status\":\"CAPTURED\"}\n",
        java.nio.file.StandardOpenOption.APPEND);
    // lie 2: MISSING_EXTERNAL — dropped from bank file
    dropLine(bankFile, refs.get(1));
    // lie 3: AMOUNT_MISMATCH — off by exactly 2000 minor in PSP file
    bumpAmount(pspFile, refs.get(2), 2000);
    // lie 4: STATUS_MISMATCH — internal says CAPTURED, external says FAILED
    swapStatus(bankFile, refs.get(3));
  }

  private void dropLine(Path f, String ref) throws IOException {
    List<String> lines = Files.readAllLines(f);
    lines.removeIf(l -> l.contains(ref));
    Files.write(f, lines);
  }

  private void bumpAmount(Path f, String ref, long delta) throws IOException {
    List<String> out = new java.util.ArrayList<>();
    for (String l : Files.readAllLines(f)) {
      if (l.contains(ref)) {
        long amt = Long.parseLong(l.replaceAll(".*\"amount_minor\":(\\d+).*", "$1")) + delta;
        l = l.replaceAll("\"amount_minor\":\\d+", "\"amount_minor\":" + amt);
      }
      out.add(l);
    }
    Files.write(f, out);
  }

  private void swapStatus(Path f, String ref) throws IOException {
    List<String> out = new java.util.ArrayList<>();
    for (String l : Files.readAllLines(f)) {
      if (l.contains(ref)) l = l.replace("CAPTURED", "FAILED");
      out.add(l);
    }
    Files.write(f, out);
  }

  /** Full ingestion + classification. Returns per-class counts. */
  public IngestResult ingest(Path pspFile, Path bankFile) throws IOException {
    Map<String, ExternalLine> internal = loadInternal();
    Map<String, ExternalLine> psp = parse(pspFile);
    Map<String, ExternalLine> bank = parse(bankFile);

    Set<String> allRefs = new HashSet<>(internal.keySet());
    allRefs.addAll(psp.keySet());
    allRefs.addAll(bank.keySet());
    System.out.println("[RECON-DBG] internal=" + internal.size() + " psp=" + psp.size()
        + " bank=" + bank.size() + " pspOnlyInPsp=" + psp.containsKey("psp_only_ref_001")
        + " allRefsHas=" + allRefs.contains("psp_only_ref_001"));

    int matched = 0, mi = 0, me = 0, am = 0, sm = 0;
    for (String ref : sorted(allRefs)) {
      ExternalLine in = internal.get(ref);
      ExternalLine pspLine = psp.get(ref);
      ExternalLine bankLine = bank.get(ref);

      String cls;
      long inAmt = in == null ? -1 : in.amountMinor();

      if (in == null) {
        cls = "MISSING_INTERNAL";                       // outside world knows, we don't
        mi++;
      } else if (pspLine == null || bankLine == null) {
        cls = "MISSING_EXTERNAL";                       // we know, an external file lost it
        me++;
      } else if (pspLine.amountMinor() != inAmt || bankLine.amountMinor() != inAmt) {
        cls = "AMOUNT_MISMATCH";
        am++;
      } else if (!pspLine.status().equals(in.status()) || !bankLine.status().equals(in.status())) {
        cls = "STATUS_MISMATCH";
        sm++;
      } else {
        cls = "MATCHED";
        matched++;
      }
      Long extAmt = pspLine != null ? pspLine.amountMinor()
          : (bankLine != null ? bankLine.amountMinor() : null);
      jdbc.update("INSERT INTO recon_breaks (id, source_file, reference, classification, "
              + "internal_amount, external_amount, detail) VALUES (?, ?, ?, ?, ?, ?, ?)",
          UUID.randomUUID(),
          pspLine != null && bankLine != null ? "PSP_REPORT+BANK_STATEMENT"
              : (pspLine != null ? "PSP_REPORT" : "BANK_STATEMENT"),
          ref, cls, in == null ? null : inAmt, extAmt, "ingested");
    }
    return new IngestResult(matched, mi, me, am, sm);
  }

  private Map<String, ExternalLine> loadInternal() {
    Map<String, ExternalLine> m = new HashMap<>();
    jdbc.query(
        "SELECT t.reference r, COALESCE(SUM(CASE WHEN e.direction='D' THEN e.amount_minor "
            + "ELSE 0 END),0) amt FROM ledger_transactions t "
            + "JOIN ledger_entries e ON e.txn_id=t.id WHERE t.reference LIKE 'pay_%' "
            + "GROUP BY t.reference",
        rs -> {
          long amt = Math.abs(rs.getLong(2));
          m.put(rs.getString(1), new ExternalLine(rs.getString(1), amt, "CAPTURED"));
        });
    return m;
  }

  private static Map<String, ExternalLine> parse(Path f) throws IOException {
    Map<String, ExternalLine> m = new HashMap<>();
    com.fasterxml.jackson.databind.ObjectMapper om =
        new com.fasterxml.jackson.databind.ObjectMapper();
    for (String line : Files.readAllLines(f)) {
      if (line.isBlank()) continue;
      var n = om.readTree(line);
      m.put(n.get("reference").asText(),
          new ExternalLine(n.get("reference").asText(),
              n.get("amount_minor").asLong(), n.get("status").asText()));
    }
    return m;
  }

  private static ExternalLine firstNonNull(ExternalLine a, ExternalLine b) {
    return a != null ? a : b;
  }

  private static List<String> sorted(Set<String> s) {
    List<String> l = new java.util.ArrayList<>(s);
    java.util.Collections.sort(l);
    return l;
  }
}
