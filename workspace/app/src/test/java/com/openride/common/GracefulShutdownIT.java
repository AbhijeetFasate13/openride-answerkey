package com.openride.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.web.client.TestRestTemplate;
import com.openride.AppApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class GracefulShutdownIT {

  private static final String[] PROPS = {
    "server.port=0",
    "spring.datasource.url=jdbc:postgresql://localhost:1/openride",
    "spring.datasource.username=openride",
    "spring.datasource.password=openride",
    "spring.datasource.hikari.connection-timeout=500",
    "spring.flyway.enabled=false"
  };

  @Test
  void inFlightRequestCompletesWhenShutdownStarts() throws Exception {
    ConfigurableApplicationContext ctx =
        new SpringApplicationBuilder(AppApplication.class)
            .web(WebApplicationType.SERVLET)
            .properties(PROPS)
            .run();

    int port = ctx.getEnvironment().getProperty("local.server.port", Integer.class);
    TestRestTemplate rest = new TestRestTemplate();
    String url = "http://localhost:" + port + "/dev/sleep?ms=2500";

    CompletableFuture<Integer> status =
        CompletableFuture.supplyAsync(
            () -> {
              ResponseEntity<String> res = rest.postForEntity(url, null, String.class);
              return res.getStatusCode().value();
            });

    Thread.sleep(500);
    long t0 = System.nanoTime();
    ctx.close();
    long closeMillis = (System.nanoTime() - t0) / 1_000_000;

    assertThat(status.get(15, TimeUnit.SECONDS)).isEqualTo(200);
    assertThat(closeMillis).isLessThan(30_000);
  }
}
