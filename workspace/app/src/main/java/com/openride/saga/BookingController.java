package com.openride.saga;

import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/bookings")
public class BookingController {

  private final BookingSagaOrchestrator saga;

  public BookingController(BookingSagaOrchestrator saga) { this.saga = saga; }

  public record Body(UUID rider_id, String pickup, String dropoff,
      String fail_at_step, String fail_compensation_at) {}

  @PostMapping
  public Map<String, Object> create(@RequestBody Body b) {
    if (b.rider_id() == null || b.pickup() == null || b.dropoff() == null) {
      throw new ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,
          "rider_id, pickup, dropoff required");
    }
    return saga.run(b.rider_id(), b.pickup(), b.dropoff(), b.fail_at_step(),
        b.fail_compensation_at());
  }
}
