package com.openride.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

@TestPropertySource(properties = {"ratelimit.capacity=50", "ratelimit.refill-per-second=25"})
class RateLimitIT extends AbstractIntegrationTest {

  private String apiKey() {
    return "it-" + UUID.randomUUID();
  }

  private ResponseEntity<String> call(String key, String path) {
    HttpHeaders headers = new HttpHeaders();
    headers.set("X-Api-Key", key);
    return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), String.class);
  }

  @Test
  void burstExhaustsBucketThenRefillsWithContractedHeaders() throws Exception {
    String key = apiKey();

    int allowed = 0;
    int rejected = 0;
    ResponseEntity<String> last = null;
    for (int i = 0; i < 60; i++) {
      last = call(key, "/api/v1/users/" + UUID.randomUUID());
      if (last.getStatusCode() == HttpStatus.TOO_MANY_REQUESTS) {
        rejected++;
      } else {
        allowed++;
      }
    }
    assertThat(allowed).isBetween(50, 55); /* refill adds ~4 tokens during the burst */
    assertThat(rejected).isGreaterThanOrEqualTo(1);

    assertThat(last.getHeaders().getFirst("X-RateLimit-Limit")).isEqualTo("50");
    long remaining = Long.parseLong(last.getHeaders().getFirst("X-RateLimit-Remaining"));
    assertThat(remaining).isBetween(0L, 50L);
    long reset = Long.parseLong(last.getHeaders().getFirst("X-RateLimit-Reset"));
    assertThat(reset).isGreaterThanOrEqualTo(1);
    assertThat(last.getHeaders().getFirst("Retry-After")).isNotNull();
    assertThat(last.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    assertThat(last.getHeaders().getContentType().toString()).contains("problem+json");

    Thread.sleep(1200);
    ResponseEntity<String> afterRefill =
        rest.exchange(
            "/api/v1/users/" + UUID.randomUUID(),
            HttpMethod.GET,
            new HttpEntity<>(new HttpHeaders() {{ set("X-Api-Key", key); }}),
            String.class);
    assertThat(afterRefill.getStatusCode()).isNotEqualTo(HttpStatus.TOO_MANY_REQUESTS);
  }
}
