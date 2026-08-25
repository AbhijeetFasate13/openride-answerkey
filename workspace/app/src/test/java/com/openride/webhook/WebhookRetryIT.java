package com.openride.webhook;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Webhook drill: receiver 500-ing → full retry schedule walked → DLQ row rich
 * enough to debug solo → configure ok → replay succeeds + signature valid.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers(disabledWithoutDocker = true)
class WebhookRetryIT {

  @Container
  static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

  @DynamicPropertySource
  static void props(DynamicPropertyRegistry r) {
    r.add("spring.datasource.url", postgres::getJdbcUrl);
    r.add("spring.datasource.username", postgres::getUsername);
    r.add("spring.datasource.password", postgres::getPassword);
    // contract schedule compressed: still SEVEN attempts
    r.add("webhook.retry.delays-ms", () -> "0,100,100,100,100,100,100");
    r.add("webhook.sweep-ms", () -> "250");
    r.add("settlement.sweep-ms", () -> "60000");
  }

  @Autowired TestRestTemplate rest;

  @Test
  void failingReceiverWalksScheduleToDlq_thenReplayDeliversSignedPayload() {
    String behaviorPath = "/api/v1/mock-merchant/config";
    rest.exchange(behaviorPath, HttpMethod.POST,
        new HttpEntity<>(Map.of("behavior", "error_500")), Map.class);

    UUID eventId = UUID.randomUUID();
    String payload = "{\"event_type\":\"payment.captured\",\"payment_id\":\""
        + UUID.randomUUID() + "\",\"amount_minor\":50000}";
    UUID id = senderEnqueue(eventId, payload);

    // walk all 7 attempts into DLQ
    Awaitility.await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
      Map<String, Object> inspected =
          rest.getForEntity("/api/v1/webhooks/dlq/" + id, Map.class).getBody();
      assertThat(inspected).isNotNull();
      assertThat(inspected.get("status")).isEqualTo("DLQ");
      assertThat((Integer) inspected.get("attempt_count")).isEqualTo(7);
    });

    Map<String, Object> row = rest.getForEntity("/api/v1/webhooks/dlq/" + id, Map.class).getBody();
    assertThat((String) row.get("last_error")).containsIgnoringCase("500");
    assertThat((String) row.get("endpoint")).contains("/mock-merchant/hook");
    assertThat((String) row.get("payload")).isEqualTo(payload);   // rich enough to debug

    // flip receiver to OK; replay → DELIVERED; merchant saw a VALID signature
    rest.exchange(behaviorPath, HttpMethod.POST,
        new HttpEntity<>(Map.of("behavior", "ok")), Map.class);
    rest.exchange("/api/v1/webhooks/dlq/" + id + "/replay", HttpMethod.POST,
        new HttpEntity<>(Map.of()), Map.class);

    Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
      Map<String, Object> after =
          rest.getForEntity("/api/v1/webhooks/dlq/" + id, Map.class).getBody();
      assertThat(after.get("status")).isEqualTo("DELIVERED");
    });
    var received = rest.getForEntity("/api/v1/mock-merchant/received", List.class).getBody();
    assertThat(received).isNotEmpty();
    Map<?, ?> last = (Map<?, ?>) ((List<?>) received).get(received.size() - 1);
    assertThat(last.get("sig_valid")).isEqualTo(true);            // E-2-adjacent: signature holds
  }

  private UUID senderEnqueue(UUID eventId, String payload) {
    // enqueue via reflection-free path: insert through the service bean
    var svc = applicationContext().getBean(WebhookSenderService.class);
    return svc.enqueue(eventId, "payment.captured",
        "http://127.0.0.1:" + port() + "/api/v1/mock-merchant/hook", payload);
  }

  @Autowired org.springframework.context.ApplicationContext ctx;
  @Autowired org.springframework.core.env.Environment env;

  private org.springframework.context.ApplicationContext applicationContext() { return ctx; }
  private int port() { return Integer.parseInt(env.getProperty("local.server.port")); }
}
