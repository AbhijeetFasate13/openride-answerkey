package com.openride.driver.api;

import java.util.UUID;

public record VehicleResponse(UUID id, String make, String model, String plate, String type) {}
