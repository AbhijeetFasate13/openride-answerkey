package com.openride.payment.adapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Append-only JSONL "PSP truth" — what the PSP ACTUALLY did, regardless of
 *  what the caller observed. Reconciliation's ground truth when files lie. */
@Component
public class PspTruthLog {

  private final Path file;
  private final ObjectMapper mapper = new ObjectMapper();

  public PspTruthLog(@Value("${psp.truth-log:logs/psp-truth.jsonl}") String path) {
    this.file = Path.of(path);
  }

  public synchronized void record(String op, UUID paymentId, String key,
      String outcome, String pspRef) {
    try {
      Files.createDirectories(file.getParent());
      String line = mapper.writeValueAsString(Map.of(
          "ts", Instant.now().toString(), "op", op,
          "payment_id", paymentId.toString(), "key", key,
          "true_outcome", outcome, "psp_ref", pspRef == null ? "" : pspRef));
      Files.writeString(file, line + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    } catch (IOException e) {
      throw new IllegalStateException("psp truth log write failed", e);
    }
  }
}
