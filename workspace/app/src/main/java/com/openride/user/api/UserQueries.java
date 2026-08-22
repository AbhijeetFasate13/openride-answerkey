package com.openride.user.api;

import java.util.UUID;

public interface UserQueries {
  UserResponse findById(UUID id);

  boolean existsById(UUID id);

  UserResponse register(CreateUserRequest request);
}
