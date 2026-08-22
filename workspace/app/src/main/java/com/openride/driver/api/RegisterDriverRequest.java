package com.openride.driver.api;


public record RegisterDriverRequest(
    String email,
    String phone,
    String name,
    String licenseNumber) {}
