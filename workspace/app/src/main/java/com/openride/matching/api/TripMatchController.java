package com.openride.matching.api;

import com.openride.matching.domain.TripMatchService;
import com.openride.matching.infra.TripDao;
import com.openride.matching.infra.TripDao.TripRow;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class TripMatchController {

  private final TripMatchService service;

  public TripMatchController(TripMatchService service) {
    this.service = service;
  }

  public record CreateTripBody(UUID rider_id, Coord pickup, Coord dropoff, String vehicle_type) {}

  public record Coord(double lat, double lng) {}

  public record OfferResponseBody(String trip_id, boolean accept) {}

  @PostMapping("/api/v1/trips")
  public ResponseEntity<Map<String, Object>> create(@RequestBody CreateTripBody body) {
    if (body == null || body.rider_id() == null || body.pickup() == null
        || body.dropoff() == null || body.vehicle_type() == null) {
      throw new com.openride.common.problems.BadRequestException("rider_id, pickup, dropoff, vehicle_type required");
    }
    var result = service.create(body.rider_id(), body.pickup().lat(), body.pickup().lng(),
        body.dropoff().lat(), body.dropoff().lng(), body.vehicle_type());
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("trip_id", result.tripId().toString());
    out.put("status", result.status());
    if (result.offeredDriverId() != null) {
      out.put("offered_driver_id", result.offeredDriverId().toString());
    }
    return ResponseEntity.status(HttpStatus.ACCEPTED).body(out);
  }

  @GetMapping("/api/v1/trips/{id}")
  public Map<String, Object> get(@PathVariable UUID id) {
    TripRow row = service.get(id)
        .orElseThrow(() -> new com.openride.common.problems.NotFoundException("trip not found"));
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("status", row.status());
    if (row.driverId() != null) {
      out.put("driver_id", row.driverId().toString());
    }
    if (row.offeredDriverId() != null) {
      out.put("offered_driver_id", row.offeredDriverId().toString());
    }
    if ("ASSIGNED".equals(row.status())) {
      // eta beyond haversine is out of scope for this guide; report 0 placeholder
      double d = haversineKm(row.pickupLat(), row.pickupLng(), row.dropoffLat(), row.dropoffLng());
      out.put("eta_s", Math.round(d / 25.0 * 3600)); // 25 km/h urban average
    }
    return out;
  }

  @PostMapping("/api/v1/drivers/{driverId}/offer-response")
  public ResponseEntity<Void> offerResponse(
      @PathVariable UUID driverId, @RequestBody OfferResponseBody body) {
    UUID tripId = UUID.fromString(body.trip_id());
    boolean accepted = service.offerResponse(driverId, tripId, body.accept());
    if (accepted) {
      return ResponseEntity.accepted().build();
    }
    throw new com.openride.common.problems.ConflictException("offer expired or taken");
  }

  private static double haversineKm(double lat1, double lng1, double lat2, double lng2) {
    return com.openride.matching.domain.Scorer.haversine(lat1, lng1, lat2, lng2) / 1000.0;
  }
}
