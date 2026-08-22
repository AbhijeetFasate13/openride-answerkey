package com.openride.driver.api;


public record AddVehicleRequest(
    String make, String model, String plate, String type) {}
