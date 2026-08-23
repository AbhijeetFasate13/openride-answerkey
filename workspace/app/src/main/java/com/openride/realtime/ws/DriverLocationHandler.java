package com.openride.realtime.ws;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openride.realtime.domain.AvailabilityService;
import com.openride.realtime.ingest.IngestFrame;
import com.openride.realtime.ingest.IngestQueue;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.PingMessage;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * WS gateway: parse → validate (bounds + monotonic ts is enforced atomically
 * in Redis by the writer's Lua script) → bounded queue.
 * Acks are coalesced: at most one {"ack":ts} per second per session.
 * Availability flips bypass the droppable queue entirely (contract).
 */
@Component
public class DriverLocationHandler extends TextWebSocketHandler {

  static final String DRIVER_ATTR = "driverId";

  private final ObjectMapper mapper = new ObjectMapper();
  private final IngestQueue<IngestFrame> queue;
  private final AvailabilityService availability;
  private final MeterRegistry registry;
  private final Counter framesIn;
  private final Counter droppedOverflow;
  private final Counter droppedStaleTs;
  private final Counter droppedInvalid;
  private final long pingIntervalSeconds;
  private final Map<String, SessionState> sessions = new ConcurrentHashMap<>();
  private final ScheduledExecutorService scheduler =
      Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().factory());

  record SessionState(WebSocketSession session, AtomicLong lastAcceptedTs,
      AtomicLong pendingAckTs) {}

  public DriverLocationHandler(IngestQueue<IngestFrame> queue,
      AvailabilityService availability, MeterRegistry registry,
      @Value("${realtime.ping-interval-seconds:15}") long pingIntervalSeconds) {
    this.queue = queue;
    this.availability = availability;
    this.registry = registry;
    this.pingIntervalSeconds = pingIntervalSeconds;
    this.framesIn = registry.counter("location_frames_in_total");
    this.droppedOverflow = registry.counter("location_frames_dropped_total", "reason", "overflow");
    this.droppedStaleTs = registry.counter("location_frames_dropped_total", "reason", "stale_ts");
    this.droppedInvalid = registry.counter("location_frames_dropped_total", "reason", "invalid");
    Gauge.builder("ws_connections_active", sessions, m -> m.size())
        .register(registry);
    scheduler.scheduleWithFixedDelay(this::flushAcksAndPing,
        1, 1, TimeUnit.SECONDS);
  }

  @Override
  public void afterConnectionEstablished(@NonNull WebSocketSession session) {
    UUID driverId = (UUID) session.getAttributes().get(DRIVER_ATTR);
    sessions.put(session.getId(),
        new SessionState(session, new AtomicLong(Long.MIN_VALUE), new AtomicLong(0)));
  }

  @Override
  public void afterConnectionClosed(@NonNull WebSocketSession session, @NonNull org.springframework.web.socket.CloseStatus status) {
    sessions.remove(session.getId());
  }

  @Override
  protected void handleTextMessage(@NonNull WebSocketSession session, @NonNull TextMessage message) {
    long entryNanos = System.nanoTime();
    SessionState state = sessions.get(session.getId());
    if (state == null) return;
    JsonNode node;
    try {
      node = mapper.readTree(message.getPayload());
    } catch (IOException e) {
      droppedInvalid.increment();
      return;
    }
    if (!node.hasNonNull("d") || !node.hasNonNull("ts")) {
      droppedInvalid.increment();
      return;
    }
    UUID driverId = parseUuid(node.get("d").asText());
    UUID headerId = (UUID) session.getAttributes().get(DRIVER_ATTR);
    if (driverId == null || (headerId != null && !headerId.equals(driverId))) {
      droppedInvalid.increment();
      return;
    }
    long ts = node.get("ts").asLong();
    if (ts <= 0) {
      droppedInvalid.increment();
      return;
    }

    if (node.hasNonNull("status")) { // availability flip — never queued/dropped
      String status = node.get("status").asText();
      if (!status.equals("ONLINE") && !status.equals("OFFLINE")) {
        droppedInvalid.increment();
        return;
      }
      try {
        availability.flip(driverId, status.equals("ONLINE"));
        markAccepted(state, ts);
      } catch (IllegalArgumentException e) {
        droppedInvalid.increment();
      }
      return;
    }

    if (!node.hasNonNull("lat") || !node.hasNonNull("lng")) {
      droppedInvalid.increment();
      return;
    }
    double lat = node.get("lat").asDouble();
    double lng = node.get("lng").asDouble();
    if (lat < -90 || lat > 90 || lng < -180 || lng > 180) {
      droppedInvalid.increment();
      return;
    }

    framesIn.increment();
    AtomicLong seen = state.lastAcceptedTs();
    long prev = seen.getAndAccumulate(ts, Math::max);
    if (prev != Long.MIN_VALUE && ts <= prev) {
      droppedStaleTs.increment(); // fast local rejection; Redis Lua is authoritative
      return;
    }
    var result = queue.offerLast(IngestFrame.of(driverId, lat, lng, ts));
    if (result.evicted() != null) {
      droppedOverflow.increment(); // oldest shed, newest admitted
    }
    markAccepted(state, ts);
    registry.timer("ingest_parse_seconds").record(System.nanoTime() - entryNanos,
        TimeUnit.NANOSECONDS);
  }

  private void markAccepted(SessionState state, long ts) {
    state.pendingAckTs().accumulateAndGet(ts, Math::max);
  }

  private long tick = 0;

  /** Coalesced acks every second; dead-connection ping on the slow cadence. */
  private synchronized void flushAcksAndPing() {
    tick++;
    boolean ping = tick % Math.max(1, pingIntervalSeconds) == 0;
    PingMessage hb = new PingMessage(ByteBuffer.wrap("hb".getBytes(StandardCharsets.UTF_8)));
    for (SessionState state : sessions.values()) {
      long pending = state.pendingAckTs().getAndSet(0);
      try {
        if (pending > 0) {
          state.session.sendMessage(new TextMessage("{\"ack\":" + pending + "}"));
        } else if (ping) {
          state.session.sendMessage(hb);
        }
      } catch (IOException e) {
        try {
          state.session.close();
        } catch (IOException ignored) {
        }
      }
    }
  }

  static UUID parseUuid(String s) {
    try {
      return UUID.fromString(s);
    } catch (IllegalArgumentException e) {
      return null;
    }
  }
}
