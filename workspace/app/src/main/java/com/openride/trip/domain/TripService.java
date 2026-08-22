package com.openride.trip.domain;

import com.openride.common.pagination.CursorCodec;
import com.openride.common.pagination.PageResponse;
import com.openride.common.problems.ConflictException;
import com.openride.common.problems.NotFoundException;
import com.openride.common.problems.UnprocessableEntityException;
import com.openride.trip.api.CreateTripRequest;
import com.openride.trip.api.TripResponse;
import com.openride.trip.infra.TripRepository;
import com.openride.user.api.UserQueries;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class TripService {

  private static final Set<String> STATUSES = Set.of("REQUESTED", "CANCELLED", "EXPIRED");

  private final TripRepository repository;
  private final UserQueries userQueries;

  public TripService(TripRepository repository, UserQueries userQueries) {
    this.repository = repository;
    this.userQueries = userQueries;
  }

  public TripResponse create(CreateTripRequest request) {
    if (!userQueries.existsById(request.riderId())) {
      throw new UnprocessableEntityException("unknown rider");
    }
    return repository.insert(request);
  }

  public TripResponse findById(UUID id) {
    return repository
        .findById(id)
        .orElseThrow(() -> new NotFoundException("trip request not found"));
  }

  public PageResponse<TripResponse> list(
      Optional<UUID> riderId, Optional<String> status, Optional<Integer> limit, Optional<String> cursor) {

    status.ifPresent(
        s -> {
          if (!STATUSES.contains(s)) {
            throw new UnprocessableEntityException("unknown status filter");
          }
        });

    int effectiveLimit = limit.orElse(20);
    if (effectiveLimit < 1) {
      throw new UnprocessableEntityException("limit must be >= 1");
    }
    int capped = Math.min(effectiveLimit, 100);

    var token = cursor.map(CursorCodec::decode).orElse(null);
    return repository.page(riderId, status, capped, token);
  }

  public TripResponse cancel(UUID id) {
    return repository
        .cancelIfRequested(id)
        .orElseThrow(
            () -> {
              repository.findById(id).orElseThrow(() -> new NotFoundException("trip request not found"));
              return new ConflictException("only REQUESTED trips can be cancelled");
            });
  }
}
