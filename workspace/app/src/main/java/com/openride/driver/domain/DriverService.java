package com.openride.driver.domain;

import com.openride.common.problems.ConflictException;
import com.openride.common.problems.UnprocessableEntityException;
import com.openride.common.problems.NotFoundException;
import com.openride.driver.api.AddVehicleRequest;
import com.openride.driver.api.DriverDetailResponse;
import com.openride.driver.api.RegisterDriverRequest;
import com.openride.driver.api.VehicleResponse;
import com.openride.driver.infra.DriverRepository;
import com.openride.user.api.UserQueries;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class DriverService {

  private final DriverRepository repository;
  private final UserQueries userQueries;

  public DriverService(DriverRepository repository, UserQueries userQueries) {
    this.repository = repository;
    this.userQueries = userQueries;
  }

  public UUID register(RegisterDriverRequest request) {
    requireText(request.email(), "email");
    requireText(request.phone(), "phone");
    requireText(request.name(), "name");
    requireText(request.licenseNumber(), "licenseNumber");
    UUID userId =
        userQueries.register(
                new com.openride.user.api.CreateUserRequest(
                    request.email(), request.phone(), request.name()))
            .id();
    try {
      repository.insertDriver(userId, request.licenseNumber());
    } catch (ConflictException e) {
      throw e;
    }
    return userId;
  }

  public VehicleResponse addVehicle(UUID driverId, AddVehicleRequest request) {
    requireText(request.make(), "make");
    requireText(request.model(), "model");
    requireText(request.plate(), "plate");
    requireDriver(driverId);
    validateVehicleType(request.type());
    return repository
        .insertVehicle(
            driverId,
            new VehicleResponse(null, request.make(), request.model(), request.plate(), request.type()))
        .orElseThrow(() -> new ConflictException("plate already registered"));
  }

  public DriverDetailResponse findById(UUID driverId) {
    return repository
        .findByIdWithVehicles(driverId)
        .orElseThrow(() -> new NotFoundException("driver not found"));
  }

  private void requireText(String v, String field) {
    if (v == null || v.isBlank()) {
      throw new UnprocessableEntityException(field + " is required");
    }
  }

  private void requireDriver(UUID driverId) {
    if (!repository.existsById(driverId)) {
      throw new NotFoundException("driver not found");
    }
  }

  private void validateVehicleType(String type) {
    if (!"BIKE".equals(type) && !"AUTO".equals(type) && !"CAR".equals(type)) {
      throw new com.openride.common.problems.UnprocessableEntityException(
          "vehicle type must be BIKE, AUTO or CAR");
    }
  }
}
