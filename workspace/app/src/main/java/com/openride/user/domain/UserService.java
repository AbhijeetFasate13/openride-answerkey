package com.openride.user.domain;

import com.openride.common.problems.ConflictException;
import com.openride.common.problems.UnprocessableEntityException;
import com.openride.common.problems.NotFoundException;
import com.openride.user.api.CreateUserRequest;
import com.openride.user.api.UserQueries;
import com.openride.user.api.UserResponse;
import com.openride.user.infra.UserRepository;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class UserService implements UserQueries {

  private final UserRepository repository;

  public UserService(UserRepository repository) {
    this.repository = repository;
  }

  public UserResponse register(CreateUserRequest request) {
    requireText(request.email(), "email");
    requireText(request.phone(), "phone");
    requireText(request.name(), "name");
    return repository
        .insert(new User(null, request.email(), request.phone(), request.name(), null))
        .map(UserService::toResponse)
        .orElseThrow(() -> new ConflictException("email or phone already registered"));
  }

  public UserResponse findById(UUID id) {
    return repository.findById(id).map(UserService::toResponse)
        .orElseThrow(() -> new NotFoundException("user not found"));
  }

  public boolean existsById(UUID id) {
    return repository.existsById(id);
  }

  private static void requireText(String v, String field) {
    if (v == null || v.isBlank()) {
      throw new UnprocessableEntityException(field + " is required");
    }
  }

  private static UserResponse toResponse(User u) {
    return new UserResponse(u.id(), u.email(), u.phone(), u.name());
  }
}
