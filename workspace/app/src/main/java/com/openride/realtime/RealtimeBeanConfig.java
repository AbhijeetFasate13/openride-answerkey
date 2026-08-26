package com.openride.realtime;

import com.openride.realtime.ingest.IngestFrame;
import com.openride.realtime.ingest.IngestQueue;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean;

/** Standalone bean definitions kept out of RealtimeWsConfig to avoid
 *  a config→handler→queue→config creation cycle. */
@Configuration
public class RealtimeBeanConfig {

  @Bean
  public IngestQueue<IngestFrame> ingestQueue(
      @Value("${realtime.queue-capacity:100000}") int capacity) {
    return new IngestQueue<>(capacity);
  }

  @Bean
  @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
  @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
      value = "realtime.ws-container", havingValue = "true", matchIfMissing = true)
  public ServletServerContainerFactoryBean wsContainer() {
    var c = new ServletServerContainerFactoryBean();
    c.setMaxSessionIdleTimeout(60_000L); // backstop for dead connections
    return c;
  }
}
