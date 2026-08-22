package com.openride.driver.api;

import java.util.List;
import java.util.UUID;

public record DriverDetailResponse(
    UUID id, String licenseNumber, double rating, String status, List<VehicleResponse> vehicles) {}
