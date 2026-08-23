package com.openride.realtime.ws;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import java.util.UUID;

@Configuration
@EnableWebSocket
public class RealtimeWsConfig implements WebSocketConfigurer {

  private final DriverLocationHandler handler;

  public RealtimeWsConfig(DriverLocationHandler handler) {
    this.handler = handler;
  }

  @Override
  public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
    registry.addHandler(handler, "/ws/v1/driver/location")
        .addInterceptors(new org.springframework.web.socket.server.HandshakeInterceptor() {
          @Override
          public boolean beforeHandshake(org.springframework.http.server.ServerHttpRequest request,
              org.springframework.http.server.ServerHttpResponse response,
              org.springframework.web.socket.WebSocketHandler wsHandler,
              java.util.Map<String, Object> attributes) {
            UUID id = driverIdFromHeader(request.getHeaders().getFirst("X-Driver-Id"));
            if (id == null) return false; // auth-lite: reject handshakes without header
            attributes.put(DriverLocationHandler.DRIVER_ATTR, id);
            return true;
          }

          @Override
          public void afterHandshake(org.springframework.http.server.ServerHttpRequest request,
              org.springframework.http.server.ServerHttpResponse response,
              org.springframework.web.socket.WebSocketHandler wsHandler, Exception exception) {
          }
        });
  }

  /** Auth-lite (guide 120 replaces): X-Driver-Id header must parse to a UUID. */
  static UUID driverIdFromHeader(String header) {
    if (header == null) return null;
    try {
      return UUID.fromString(header);
    } catch (IllegalArgumentException e) {
      return null;
    }
  }
}
