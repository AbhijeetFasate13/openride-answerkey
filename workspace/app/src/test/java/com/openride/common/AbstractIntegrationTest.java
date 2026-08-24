package com.openride.common;

import com.jayway.jsonpath.JsonPath;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.testcontainers.containers.PostgreSQLContainer;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public abstract class AbstractIntegrationTest {

  static final PostgreSQLContainer<?> POSTGRES =
      new PostgreSQLContainer<>("postgres:16-alpine")
          .withCommand("postgres -c max_connections=400");

  static {
    POSTGRES.start();
  }

  @org.springframework.test.context.DynamicPropertySource
  static void datasource(org.springframework.test.context.DynamicPropertyRegistry registry) {
    // F-050-02: dscacheutil returns ::1 before 127.0.0.1 on this host right now;
    // container-mapped ports are IPv4-only, so pin the JDBC host explicitly.
    registry.add("spring.datasource.url",
        () -> POSTGRES.getJdbcUrl().replace("localhost", "127.0.0.1"));
    registry.add("spring.datasource.username", POSTGRES::getUsername);
    registry.add("spring.datasource.password", POSTGRES::getPassword);
    registry.add("spring.datasource.hikari.connection-timeout", () -> "2000");
  }

  // F-060-12/F-060-13: broker isolation for non-Kafka ITs lives in the POM
  // (system property spring.kafka.bootstrap-servers=127.0.0.1:1 for every test
  // JVM) because same-key @DynamicPropertySource precedence across the class
  // hierarchy proved unreliable. Kafka ITs override via @DynamicPropertySource,
  // which outranks system properties by documented Spring order.

  @Autowired public TestRestTemplate rest;

  public UUID createRider(String email) {
    String phone = "+919" + String.format("%09d", Math.abs(email.hashCode()) % 1_000_000_000);
    var body =
        "{\"email\":\"" + email + "\",\"phone\":\"" + phone + "\",\"name\":\"Rider " + email + "\"}";
    ResponseEntity<String> res =
        rest.postForEntity("/api/v1/users", jsonEntity(body), String.class);
    assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    return UUID.fromString(JsonPath.read(res.getBody(), "$.id"));
  }

  public static HttpEntity<String> jsonEntity(String body) {
    HttpHeaders headers = new HttpHeaders();
    headers.set("Content-Type", "application/json");
    return new HttpEntity<>(body, headers);
  }
}
