package com.openride.driver.api;

import com.openride.driver.domain.DriverService;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/drivers")
public class DriverController {

  private final DriverService service;

  public DriverController(DriverService service) {
    this.service = service;
  }

  @PostMapping
  ResponseEntity<Void> register(@RequestBody RegisterDriverRequest request) {
    UUID driverId = service.register(request);
    return ResponseEntity.created(URI.create("/api/v1/drivers/" + driverId)).build();
  }

  @PostMapping("/{id}/vehicles")
  ResponseEntity<VehicleResponse> addVehicle(
      @PathVariable UUID id, @RequestBody AddVehicleRequest request) {
    VehicleResponse created = service.addVehicle(id, request);
    return ResponseEntity.created(URI.create("/api/v1/drivers/" + id)).body(created);
  }

  @GetMapping("/{id}")
  ResponseEntity<DriverDetailResponse> get(@PathVariable UUID id) {
    return ResponseEntity.ok(service.findById(id));
  }
}
