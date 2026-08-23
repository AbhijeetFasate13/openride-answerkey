package com.openride.trip.fsm;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class FsmWritePathLawTest {

  private static final Pattern UPDATE_TRIPS =
      Pattern.compile("(?is)UPDATE\\s+trips\\s+SET\\s+(.*?)(WHERE|$)");
  private static final Pattern ASSIGNS_STATUS = Pattern.compile("(?i)\\bstatus\\s*=");
  private static final Path MAIN =
      Path.of("src", "main", "java", "com", "openride");

  private boolean writesStatus(String source) {
    var m = UPDATE_TRIPS.matcher(source);
    while (m.find()) {
      if (ASSIGNS_STATUS.matcher(m.group(1)).find()) return true;
    }
    return false;
  }

  @Test
  void onlyTransitServiceWritesTripStatus() throws IOException {
    try (Stream<Path> sources = Files.walk(MAIN)) {
      var offenders = sources
          .filter(p -> p.toString().endsWith(".java"))
          .filter(p -> !p.endsWith("TransitService.java"))
          .filter(p -> {
            try {
              return writesStatus(Files.readString(p));
            } catch (IOException e) {
              throw new UncheckedIOException(e);
            }
          })
          .toList();
      assertThat(offenders).isEmpty();
    }
  }

  private static final class UncheckedIOException extends RuntimeException {
    UncheckedIOException(IOException cause) {
      super(cause);
    }
  }
}
