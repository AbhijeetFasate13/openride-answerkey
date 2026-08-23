package com.openride.driver.domain;

import com.openride.common.cache.CommonRedisCache;
import com.openride.common.cache.SingleFlight;
import com.openride.common.problems.ConflictException;
import com.openride.common.problems.NotFoundException;
import com.openride.common.problems.UnprocessableEntityException;
import com.openride.driver.api.AddVehicleRequest;
import com.openride.driver.api.DriverDetailResponse;
import com.openride.driver.api.RegisterDriverRequest;
import com.openride.driver.api.VehicleResponse;
import com.openride.driver.infra.DriverRepository;
import com.openride.user.api.UserQueries;
import java.time.Duration;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class DriverService {

  public static final Duration DRIVER_TTL = Duration.ofSeconds(120);

  private final DriverRepository repository;
  private final UserQueries userQueries;
  private final CommonRedisCache cache;
  private final SingleFlight singleFlight;

  public DriverService(
      DriverRepository repository,
      UserQueries userQueries,
      CommonRedisCache cache,
      SingleFlight singleFlight) {
    this.repository = repository;
    this.userQueries = userQueries;
    this.cache = cache;
    this.singleFlight = singleFlight;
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
    cache.evict(detailKey(userId), negativeKey(userId));
    return userId;
  }

  public VehicleResponse addVehicle(UUID driverId, AddVehicleRequest request) {
    requireText(request.make(), "make");
    requireText(request.model(), "model");
    requireText(request.plate(), "plate");
    requireDriver(driverId);
    validateVehicleType(request.type());
    VehicleResponse created =
        repository
            .insertVehicle(
                driverId,
                new VehicleResponse(
                    null, request.make(), request.model(), request.plate(), request.type()))
            .orElseThrow(() -> new ConflictException("plate already registered"));
    cache.evict(detailKey(driverId));
    return created;
  }

  public DriverDetailResponse findById(UUID driverId) {
    String key = detailKey(driverId);
    DriverDetailResponse cached = cache.get(key, DriverDetailResponse.class, "driver");
    if (cached != null) {
      return cached;
    }
    if (cache.hasMarker(negativeKey(driverId))) {
      throw new NotFoundException("driver not found");
    }
    return singleFlight.run(key, () -> {
      DriverDetailResponse doubleChecked = cache.get(key, DriverDetailResponse.class, "driver");
      if (doubleChecked != null) {
        return doubleChecked;
      }
      DriverDetailResponse found = repository.findByIdWithVehicles(driverId).orElse(null);
      if (found == null) {
        cache.putMarker(negativeKey(driverId), cache.withJitter(Duration.ofSeconds(60)));
        throw new NotFoundException("driver not found");
      }
      cache.put(key, found, cache.withJitter(DRIVER_TTL), "driver");
      return found;
    });
  }

  public static String detailKey(UUID id) {
    return "driver:" + id;
  }

  public static String negativeKey(UUID id) {
    return "neg:driver:" + id;
  }

  private void requireDriver(UUID driverId) {
    if (!repository.existsById(driverId)) {
      throw new NotFoundException("driver not found");
    }
  }

  private void requireText(String v, String field) {
    if (v == null || v.isBlank()) {
      throw new UnprocessableEntityException(field + " is required");
    }
  }

  private void validateVehicleType(String type) {
    if (!"BIKE".equals(type) && !"AUTO".equals(type) && !"CAR".equals(type)) {
      throw new UnprocessableEntityException("vehicle type must be BIKE, AUTO or CAR");
    }
  }
}
