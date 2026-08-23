package com.openride.realtime.domain;

import com.openride.realtime.infra.LocationStore;
import com.openride.realtime.infra.RealtimeDriverRepository;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * Availability flip path (contract: durable state, NEVER Redis-only, NEVER
 * dropped under overload). Runs synchronously on the connection's virtual
 * thread — it deliberately bypasses the droppable location queue.
 * Order: Postgres first (truth), then Redis flag — a crash between them
 * leaves Redis stale-but-expiring (TTL 90s), never the reverse.
 */
@Service
public class AvailabilityService {

  private static final Logger log = LoggerFactory.getLogger(AvailabilityService.class);

  private final RealtimeDriverRepository drivers;
  private final LocationStore store;
  private final MeterRegistry registry;

  public AvailabilityService(RealtimeDriverRepository drivers, LocationStore store,
      MeterRegistry registry) {
    this.drivers = drivers;
    this.store = store;
    this.registry = registry;
  }

  public void flip(UUID driverId, boolean online) {
    if (!drivers.existsById(driverId)) {
      throw new IllegalArgumentException("unknown driver " + driverId);
    }
    drivers.updateStatus(driverId, online);
    // copy vehicle_type into the pos hash so nearby needs no PG join per read
    drivers.firstVehicleType(driverId)
        .ifPresent(t -> store.setVehicleType(driverId, t));
    store.setAvailability(driverId, online);
    registry.counter("availability_flips_total", "to", online ? "online" : "offline")
        .increment();
    log.debug("availability flip driver={} online={}", driverId, online);
  }
}
