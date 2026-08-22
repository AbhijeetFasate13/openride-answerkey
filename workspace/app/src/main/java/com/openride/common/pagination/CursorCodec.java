package com.openride.common.pagination;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

public final class CursorCodec {

  public record PageToken(Instant requestedAt, UUID id) {}

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private CursorCodec() {}

  public static String encode(PageToken token) {
    try {
      String json =
          MAPPER.writeValueAsString(
              new String[] {token.requestedAt().toString(), token.id().toString()});
      return Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  public static PageToken decode(String cursor) {
    try {
      String[] parts = MAPPER.readValue(Base64.getUrlDecoder().decode(cursor), String[].class);
      return new PageToken(Instant.parse(parts[0]), UUID.fromString(parts[1]));
    } catch (RuntimeException | java.io.IOException e) {
      throw new com.openride.common.problems.BadRequestException("malformed cursor");
    }
  }
}
