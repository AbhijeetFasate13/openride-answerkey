package com.openride.common;

import com.jayway.jsonpath.JsonPath;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public abstract class AbstractIntegrationTest {

  static final PostgreSQLContainer<?> POSTGRES =
      new PostgreSQLContainer<>("postgres:16-alpine")
          .withCommand("postgres -c max_connections=400");

  static {
    POSTGRES.start();
  }

  @DynamicPropertySource
  static void datasource(DynamicPropertyRegistry registry) {
    // F-050-02: dscacheutil returns ::1 before 127.0.0.1 on this host right now;
    // container-mapped ports are IPv4-only, so pin the JDBC host explicitly.
    registry.add("spring.datasource.url",
        () -> POSTGRES.getJdbcUrl().replace("localhost", "127.0.0.1"));
    registry.add("spring.datasource.username", POSTGRES::getUsername);
    registry.add("spring.datasource.password", POSTGRES::getPassword);
    registry.add("spring.datasource.hikari.connection-timeout", () -> "2000");
  }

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
