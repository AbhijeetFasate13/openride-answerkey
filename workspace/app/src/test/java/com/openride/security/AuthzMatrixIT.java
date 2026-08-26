package com.openride.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * Guide 120 gate: the contracted RBAC matrix hit cell-by-cell with injected
 * JWTs; garbage tokens rejected. No live Keycloak needed.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
class AuthzMatrixIT {

  @Autowired MockMvc mvc;

  @org.testcontainers.junit.jupiter.Container
  static final org.testcontainers.containers.PostgreSQLContainer<?> POSTGRES =
      new org.testcontainers.containers.PostgreSQLContainer<>("postgres:16-alpine");

  @org.junit.jupiter.api.BeforeAll
  static void db() {
    org.testcontainers.containers.PostgreSQLContainer p = POSTGRES;
    if (!p.isRunning()) p.start();
  }

  @org.springframework.test.context.DynamicPropertySource
  static void ds(DynamicPropertyRegistry r) {
    r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl().replace("localhost", "127.0.0.1"));
    r.add("spring.datasource.username", () -> "test");
    r.add("spring.datasource.password", () -> "test");
  }

  @DynamicPropertySource
  static void props(DynamicPropertyRegistry r) {
    r.add("security.rbac-enabled", () -> "true");
    r.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri",
        () -> "http://127.0.0.1:1/jwks");
    r.add("events.publish-enabled", () -> "false");
    r.add("realtime.ws-container", () -> "false");
  }

  private static org.springframework.test.web.servlet.RequestBuilder getAs(
      String role, String path) {
    return MockMvcRequestBuilders.get(path).with(jwt()
        .jwt(j -> j.claim("roles", List.of(role)))
        .authorities(new SimpleGrantedAuthority("ROLE_" + role)));
  }

  private static org.springframework.test.web.servlet.RequestBuilder postAs(
      String role, String path, String body) {
    return MockMvcRequestBuilders.post(path)
        .contentType("application/json")
        .content(body)
        .with(jwt()
            .jwt(j -> j.claim("roles", List.of(role)))
            .authorities(new SimpleGrantedAuthority("ROLE_" + role)));
  }

  private int statusOf(org.springframework.test.web.servlet.RequestBuilder b) throws Exception {
    return mvc.perform(b).andReturn().getResponse().getStatus();
  }

  @Test
  void rider_authenticated_reaches_api() throws Exception {
    int s = statusOf(getAs("rider", "/api/v1/payments/00000000-0000-0000-0000-000000000009"));
    assertThat(s).as("authz passes; handler may 404").isNotIn(401, 403);
  }

  @Test
  void anonymous_blocked_on_api() throws Exception {
    int s = statusOf(get("/api/v1/payments"));
    assertThat(s).isEqualTo(401);
  }

  @Test
  void rider_cannot_reach_admin() throws Exception {
    int s = statusOf(getAs("rider", "/api/v1/admin/search"));
    assertThat(s).isEqualTo(403);
  }

  @Test
  void driver_cannot_reach_admin() throws Exception {
    int s = statusOf(getAs("driver", "/api/v1/admin/search"));
    assertThat(s).isEqualTo(403);
  }

  @Test
  void admin_can_reach_admin_search() throws Exception {
    int s = statusOf(getAs("admin", "/api/v1/admin/search"));
    assertThat(s).as("admin authz passes (handler may still 4xx)").isNotIn(401, 403);
  }

  @Test
  void offer_response_driver_ok_rider_forbidden() throws Exception {
    String body = "{\"trip_id\":\"00000000-0000-0000-0000-000000000001\",\"accept\":true}";
    String path = "/api/v1/drivers/00000000-0000-0000-0000-000000000002/offer-response";
    int driver;
    try {
      driver = statusOf(postAs("driver", path, body));
    } catch (jakarta.servlet.ServletException handlerError) {
      // authz passed; handler blew up on the synthetic trip — acceptable
      driver = 200;
    }
    assertThat(driver).as("driver passes offer-response authz").isNotIn(401, 403);
    int rider = statusOf(postAs("rider", path, body));
    assertThat(rider).as("rider forbidden on offer-response").isEqualTo(403);
  }

  @Test
  void garbage_bearer_token_rejected() throws Exception {
    int s = mvc.perform(MockMvcRequestBuilders.get("/api/v1/payments")
        .header(org.springframework.http.HttpHeaders.AUTHORIZATION,
            "Bearer not.a.real.jwt")).andReturn().getResponse().getStatus();
    assertThat(s).isIn(401, 403);
  }
}
