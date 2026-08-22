package com.openride.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class UserFlowIT extends AbstractIntegrationTest {

  private static final String EMAIL = "user-flow-" + UUID.randomUUID() + "@example.com";

  @Test
  void createGetDuplicateConflictAndMissing() {
    UUID id = createRider(EMAIL);

    ResponseEntity<String> got = rest.getForEntity("/api/v1/users/" + id, String.class);
    assertThat(got.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(got.getHeaders().getContentType().toString()).contains("application/json");
    assertThat(Json.<String>read(got.getBody(), "$.email")).isEqualTo(EMAIL);

    ResponseEntity<String> dup =
        rest.postForEntity(
            "/api/v1/users",
            jsonEntity(
                "{\"email\":\"" + EMAIL.toUpperCase() + "\",\"phone\":\"+919876543210\","
                    + "\"name\":\"Dup Email\"}"),
            String.class);
    assertThat(dup.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

    UUID other = createRider("user-flow-" + UUID.randomUUID() + "@example.com");
    ResponseEntity<String> gotOther = rest.getForEntity("/api/v1/users/" + other, String.class);
    String otherPhone = Json.read(gotOther.getBody(), "$.phone");
    ResponseEntity<String> dupPhone =
        rest.postForEntity(
            "/api/v1/users",
            jsonEntity(
                "{\"email\":\"user-flow-" + UUID.randomUUID() + "@example.com\",\"phone\":\""
                    + otherPhone + "\",\"name\":\"Dup Phone\"}"),
            String.class);
    assertThat(dupPhone.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

    ResponseEntity<String> missing =
        rest.getForEntity("/api/v1/users/" + UUID.randomUUID(), String.class);
    assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(missing.getHeaders().getContentType().toString()).contains("problem+json");
  }

  @Test
  void blankFieldsAreUnprocessable() {
    ResponseEntity<String> res =
        rest.postForEntity(
            "/api/v1/users",
            jsonEntity("{\"email\":\"\",\"phone\":\"+919000000001\",\"name\":\"X\"}"),
            String.class);
    assertThat(res.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
  }

  static final class Json {
    static <T> T read(String body, String path) {
      return com.jayway.jsonpath.JsonPath.parse(body).read(path);
    }
  }
}
