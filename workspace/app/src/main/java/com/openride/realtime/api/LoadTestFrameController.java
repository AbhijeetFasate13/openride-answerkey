package com.openride.realtime.api;

import com.openride.realtime.domain.AvailabilityService;
import com.openride.realtime.ingest.IngestFrame;
import com.openride.realtime.ingest.IngestQueue;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * HTTP mirror of the WS location frame path (guide 110 load mix, A-1103):
 * lets the open-loop k6 scenario exercise the identical ingest queue/Redis
 * pipeline without a socket rig. Tracked-but-unsheddable like other
 * loadtest routes; enabled only with resilience.internal-enabled=true.
 */
@RestController
@RequestMapping("/api/v1/loadtest")
@ConditionalOnProperty(value = "resilience.internal-enabled", havingValue = "true")
public class LoadTestFrameController {

  private final IngestQueue<IngestFrame> queue;
  private final AvailabilityService availability;

  public LoadTestFrameController(IngestQueue<IngestFrame> queue,
      AvailabilityService availability) {
    this.queue = queue;
    this.availability = availability;
  }

  @PostMapping("/frame")
  public Map<String, Object> frame(@RequestBody Map<String, Object> body) {
    UUID drv;
    try {
      drv = UUID.fromString(String.valueOf(body.get("driver_id")));
    } catch (Exception e) {
      drv = UUID.nameUUIDFromBytes(
          String.valueOf(body.get("driver_id")).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    double lat = Double.parseDouble(String.valueOf(body.get("lat")));
    double lng = Double.parseDouble(String.valueOf(body.get("lng")));
    long ts = Long.parseLong(String.valueOf(body.getOrDefault("ts",
        System.currentTimeMillis())));
    if (Boolean.parseBoolean(String.valueOf(body.getOrDefault("online", "false")))) {
      availability.flip(drv, true);                 // ladder rig: keep fleet available
    }
    queue.offerLast(IngestFrame.of(drv, lat, lng, ts));  // droppable by design
    return Map.of("accepted", true);
  }
}
