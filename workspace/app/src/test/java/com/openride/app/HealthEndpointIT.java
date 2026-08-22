package com.openride.app;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers(disabledWithoutDocker = true)
class HealthEndpointIT {

  @Container
  static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

  @DynamicPropertySource
  static void datasource(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", postgres::getJdbcUrl);
    registry.add("spring.datasource.username", postgres::getUsername);
    registry.add("spring.datasource.password", postgres::getPassword);
  }

  @Autowired TestRestTemplate rest;

  @Test
  void readyzTracksDatabaseLifecycle() throws Exception {
    assertThat(rest.getForEntity("/readyz", String.class).getStatusCode())
        .isEqualTo(HttpStatus.OK);

    postgres.stop();
    ResponseEntity<String> down = rest.getForEntity("/readyz", String.class);
    assertThat(down.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);

    postgres.start();
    long deadline = System.currentTimeMillis() + 20_000;
    HttpStatusCode status;
    do {
      status = rest.getForEntity("/readyz", String.class).getStatusCode();
      if (status.value() != 200) {
        Thread.sleep(500);
      }
    } while (status.value() != 200 && System.currentTimeMillis() < deadline);
    assertThat(status.value()).isEqualTo(200);
  }

  @Test
  void healthzContractBody() {
    ResponseEntity<String> res = rest.getForEntity("/healthz", String.class);
    assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(res.getBody()).isEqualTo("{\"status\":\"ok\"}");
  }
}
