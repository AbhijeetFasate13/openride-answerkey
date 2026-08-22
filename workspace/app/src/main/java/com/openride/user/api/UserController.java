package com.openride.user.api;

import com.openride.user.domain.UserService;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/users")
public class UserController {

  private final UserService service;

  public UserController(UserService service) {
    this.service = service;
  }

  @PostMapping
  ResponseEntity<UserResponse> create(@RequestBody CreateUserRequest request) {
    UserResponse created = service.register(request);
    return ResponseEntity.created(URI.create("/api/v1/users/" + created.id())).body(created);
  }

  @GetMapping("/{id}")
  ResponseEntity<UserResponse> get(@PathVariable UUID id) {
    return ResponseEntity.ok(service.findById(id));
  }
}
