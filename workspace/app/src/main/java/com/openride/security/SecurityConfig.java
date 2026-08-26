package com.openride.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Guide 120 RBAC (contract §3): JWT resource server; roles claim from Keycloak;
 * matrix enforced here and tested cell-by-cell in AuthzMatrixIT.
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

  @Bean
  @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
      value = "security.rbac-enabled", havingValue = "true")
  public SecurityFilterChain rbacChain(HttpSecurity http) throws Exception {
    JwtGrantedAuthoritiesConverter roles = new JwtGrantedAuthoritiesConverter();
    roles.setAuthoritiesClaimName("roles");
    roles.setAuthorityPrefix("ROLE_");
    JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
    converter.setJwtGrantedAuthoritiesConverter(roles);

    http.authorizeHttpRequests(auth -> auth
        .requestMatchers("/actuator/**", "/healthz", "/readyz", "/internal/**",
            "/api/v1/loadtest/**", "/dev/**").permitAll()
        .requestMatchers(HttpMethod.GET, "/api/v1/admin/**").hasRole("admin")
        .requestMatchers("/api/v1/mock-merchant/**").hasRole("admin")
        .requestMatchers(org.springframework.http.HttpMethod.POST,
            "/api/v1/drivers/*/offer-response").hasAnyRole("driver", "admin")
        .requestMatchers(org.springframework.http.HttpMethod.POST,
            "/api/v1/drivers/*/vehicles").hasAnyRole("driver", "admin")
        .requestMatchers("/api/v1/**").authenticated()
        .anyRequest().denyAll())
      .oauth2ResourceServer(o -> o.jwt(j -> j.jwtAuthenticationConverter(converter)));
    return http.build();
  }

  /** Open chain when RBAC is disabled (pre-120 behavior, tests + local). */
  @Bean
  @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
      value = "security.rbac-enabled", havingValue = "false", matchIfMissing = true)
  public SecurityFilterChain openChain(HttpSecurity http) throws Exception {
    http.authorizeHttpRequests(a -> a.anyRequest().permitAll())
        .csrf(c -> c.disable());
    return http.build();
  }
}
