package com.openride.trip.api;

import com.openride.common.pagination.PageResponse;
import com.openride.common.problems.UnprocessableEntityException;
import com.openride.trip.domain.TripService;
import java.net.URI;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/trip-requests")
public class TripController {

  private final TripService service;

  public TripController(TripService service) {
    this.service = service;
  }

  @PostMapping
  ResponseEntity<TripResponse> create(@RequestBody CreateTripRequest request) {
    validate(request);
    TripResponse created = service.create(request);
    return ResponseEntity.created(URI.create("/api/v1/trip-requests/" + created.id())).body(created);
  }

  @GetMapping("/{id}")
  ResponseEntity<TripResponse> get(@PathVariable UUID id) {
    return ResponseEntity.ok(service.findById(id));
  }

  @GetMapping
  PageResponse<TripResponse> list(
      @RequestParam Optional<UUID> rider_id,
      @RequestParam Optional<String> status,
      @RequestParam Optional<Integer> limit,
      @RequestParam Optional<String> cursor) {
    return service.list(rider_id, status, limit, cursor);
  }

  @PatchMapping("/{id}/cancel")
  ResponseEntity<TripResponse> cancel(@PathVariable UUID id) {
    return ResponseEntity.ok(service.cancel(id));
  }

  private static void validate(CreateTripRequest r) {
    checkCoord("pickup.lat", r.pickup().lat(), -90, 90);
    checkCoord("pickup.lng", r.pickup().lng(), -180, 180);
    checkCoord("dropoff.lat", r.dropoff().lat(), -90, 90);
    checkCoord("dropoff.lng", r.dropoff().lng(), -180, 180);
  }

  private static void checkCoord(String field, double v, double min, double max) {
    if (Double.isNaN(v) || v < min || v > max) {
      throw new UnprocessableEntityException(field + " out of range");
    }
  }
}
