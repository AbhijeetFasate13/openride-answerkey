package com.openride.common.pagination;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.openride.common.problems.BadRequestException;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CursorCodecTest {

  @Test
  void roundTripsToken() {
    var token = new CursorCodec.PageToken(Instant.ofEpochMilli(1755700000123L), UUID.randomUUID());
    var decoded = CursorCodec.decode(CursorCodec.encode(token));
    assertThat(decoded.requestedAt().toEpochMilli()).isEqualTo(token.requestedAt().toEpochMilli());
    assertThat(decoded.id()).isEqualTo(token.id());
  }

  @Test
  void rejectsGarbageCursorAs400() {
    assertThatThrownBy(() -> CursorCodec.decode("%%%not-a-token%%%"))
        .isInstanceOf(BadRequestException.class);
  }

  @Test
  void rejectsValidBase64ButWrongShape() {
    String notJson = java.util.Base64.getUrlEncoder()
        .encodeToString("hello world".getBytes());
    assertThatThrownBy(() -> CursorCodec.decode(notJson))
        .isInstanceOf(BadRequestException.class);
  }
}
