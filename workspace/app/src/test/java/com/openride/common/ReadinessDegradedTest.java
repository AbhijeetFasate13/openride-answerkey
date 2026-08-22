package com.openride.common;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.datasource.url=jdbc:postgresql://localhost:1/openride",
      "spring.datasource.username=openride",
      "spring.datasource.password=openride",
      "spring.datasource.hikari.connection-timeout=500",
      "spring.flyway.enabled=false"
    })
@TestPropertySource(properties = "spring.datasource.hikari.initialization-fail-timeout=-1")
class ReadinessDegradedTest {

  @Autowired TestRestTemplate rest;

  @Test
  void readyzIs503WhenDatabaseUnreachable() {
    ResponseEntity<String> res = rest.getForEntity("/readyz", String.class);
    assertThat(res.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
  }

  @Test
  void healthzStays200WhenDatabaseUnreachable() {
    ResponseEntity<String> res = rest.getForEntity("/healthz", String.class);
    assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(res.getBody()).isEqualTo("{\"status\":\"ok\"}");
  }
}
