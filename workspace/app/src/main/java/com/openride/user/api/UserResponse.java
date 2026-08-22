package com.openride.user.api;

import java.util.UUID;

public record UserResponse(UUID id, String email, String phone, String name) {}
