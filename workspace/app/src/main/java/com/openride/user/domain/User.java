package com.openride.user.domain;

import java.time.OffsetDateTime;
import java.util.UUID;

public record User(UUID id, String email, String phone, String name, OffsetDateTime createdAt) {}
