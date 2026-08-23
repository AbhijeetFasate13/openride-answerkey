package com.openride.user.domain;

import com.openride.common.cache.CommonRedisCache;
import com.openride.common.cache.SingleFlight;
import com.openride.common.problems.ConflictException;
import com.openride.common.problems.NotFoundException;
import com.openride.common.problems.UnprocessableEntityException;
import com.openride.user.api.CreateUserRequest;
import com.openride.user.api.UserQueries;
import com.openride.user.api.UserResponse;
import com.openride.user.infra.UserRepository;
import java.time.Duration;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class UserService implements UserQueries {

  public static final Duration USER_TTL = Duration.ofSeconds(300);

  private final UserRepository repository;
  private final CommonRedisCache cache;
  private final SingleFlight singleFlight;
  private final long loaderDelayMs;

  public UserService(
      UserRepository repository,
      CommonRedisCache cache,
      SingleFlight singleFlight,
      @org.springframework.beans.factory.annotation.Value(
          "${user-cache-loader-delay-ms:0}") long loaderDelayMs) {
    this.repository = repository;
    this.cache = cache;
    this.singleFlight = singleFlight;
    this.loaderDelayMs = loaderDelayMs;
  }

  public UserResponse register(CreateUserRequest request) {
    requireText(request.email(), "email");
    requireText(request.phone(), "phone");
    requireText(request.name(), "name");
    UserResponse created =
        repository
            .insert(new User(null, request.email(), request.phone(), request.name(), null))
            .map(UserService::toResponse)
            .orElseThrow(() -> new ConflictException("email or phone already registered"));
    cache.evict(userKey(created.id()), negativeKey(created.id()));
    return created;
  }

  public UserResponse findById(UUID id) {
    String key = userKey(id);
    UserResponse cached = cache.get(key, UserResponse.class, "user");
    if (cached != null) {
      return cached;
    }
    if (cache.hasMarker(negativeKey(id))) {
      throw new NotFoundException("user not found");
    }
    return singleFlight.run(key, () -> {
      UserResponse doubleChecked = cache.get(key, UserResponse.class, "user");
      if (doubleChecked != null) {
        return doubleChecked;
      }
      sleepIfTestSeam();
      User found =
          repository.findById(id).orElse(null);
      if (found == null) {
        cache.putMarker(negativeKey(id), cache.withJitter(Duration.ofSeconds(60)));
        throw new NotFoundException("user not found");
      }
      UserResponse response = toResponse(found);
      cache.put(key, response, cache.withJitter(USER_TTL), "user");
      return response;
    });
  }

  public boolean existsById(UUID id) {
    return repository.existsById(id);
  }

  private void sleepIfTestSeam() {
    if (loaderDelayMs > 0) {
      try {
        Thread.sleep(loaderDelayMs);
      } catch (InterruptedException ignored) {
        Thread.currentThread().interrupt();
      }
    }
  }

  public static String userKey(UUID id) {
    return "user:" + id;
  }

  public static String negativeKey(UUID id) {
    return "neg:user:" + id;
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
