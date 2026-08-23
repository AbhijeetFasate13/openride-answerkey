package com.openride.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

@TestPropertySource(properties = {"ratelimit.capacity=50", "ratelimit.refill-per-second=1"})
class RateLimitIT extends AbstractIntegrationTest {

  private String apiKey() {
    return "it-" + UUID.randomUUID();
  }

  private final org.springframework.web.client.RestTemplate direct;

  {
    org.springframework.web.client.RestTemplate t =
        new org.springframework.web.client.RestTemplate(
            new org.springframework.http.client.SimpleClientHttpRequestFactory());
    t.setErrorHandler(new org.springframework.web.client.ResponseErrorHandler() {
      @Override
      public boolean hasError(org.springframework.http.client.ClientHttpResponse r) {
        return false;
      }

      @Override
      public void handleError(org.springframework.http.client.ClientHttpResponse r) { }
    });
    direct = t;
  }

  @org.springframework.boot.test.web.server.LocalServerPort int port;

  private String base() {
    return "http://127.0.0.1:" + port;
  }

  private ResponseEntity<String> call(String key, String path) {
    HttpHeaders headers = new HttpHeaders();
    headers.set("X-Api-Key", key);
    return direct.exchange(base() + path, HttpMethod.GET, new HttpEntity<>(headers), String.class);
  }

  @Test
  void burstExhaustsBucketThenRefillsWithContractedHeaders() throws Exception {
    String key = apiKey();

    int allowed = 0;
    int rejected = 0;
    ResponseEntity<String> last = null;
    for (int i = 0; i < 200; i++) {
      last = call(key, "/api/v1/users/" + UUID.randomUUID());
      if (last.getStatusCode() == HttpStatus.TOO_MANY_REQUESTS) {
        rejected++;
      } else {
        allowed++;
        if (i >= 95 && i <= 100) {
          System.out.println("[rl4] idx=" + i + " status=" + last.getStatusCode()
              + " rem=" + last.getHeaders().getFirst("X-RateLimit-Remaining")
              + " retryAfter=" + last.getHeaders().getFirst("Retry-After")
              + " body=" + (last.getBody() == null ? "null" : last.getBody().substring(0, Math.min(100, last.getBody().length()))));
        }
      }
    }
    assertThat(allowed).isGreaterThanOrEqualTo(50)
        .as("first `capacity` requests must be allowed");
    assertThat(rejected).isGreaterThanOrEqualTo(100)
        .as("demand must dwarf capacity + worst-case refill");

    assertThat(last.getHeaders().getFirst("X-RateLimit-Limit")).isEqualTo("50");
    long remaining = Long.parseLong(last.getHeaders().getFirst("X-RateLimit-Remaining"));
    assertThat(remaining).isBetween(0L, 50L);
    long reset = Long.parseLong(last.getHeaders().getFirst("X-RateLimit-Reset"));
    assertThat(reset).isGreaterThanOrEqualTo(1);
    assertThat(last.getHeaders().getFirst("Retry-After")).isNotNull();
    assertThat(last.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    assertThat(last.getHeaders().getContentType().toString()).contains("problem+json");

    Thread.sleep(1500); /* +1..2 tokens at the contracted refill arithmetic */
    ResponseEntity<String> afterRefill =
        rest.exchange(
            "/api/v1/users/" + UUID.randomUUID(),
            HttpMethod.GET,
            new HttpEntity<>(new HttpHeaders() {{ set("X-Api-Key", key); }}),
            String.class);
    assertThat(afterRefill.getStatusCode()).isNotEqualTo(HttpStatus.TOO_MANY_REQUESTS);
  }
}
