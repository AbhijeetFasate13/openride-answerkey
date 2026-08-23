package com.openride.matching.domain;

import com.openride.matching.infra.TripDao;
import com.openride.matching.infra.TripDao.TripRow;
import com.openride.matching.reservation.ReservationStrategy;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Trip lifecycle stub + offer loop (guide 040 tasks 4/9).
 * States minimal but real: MATCHING → ASSIGNED | EXPIRED.
 * Candidate queue is in-memory per JVM (single-instance dev contract);
 * reservation correctness itself does NOT depend on this — T-1 holds at the
 * strategy layer across JVMs.
 */
@Service
public class TripMatchService {

  private static final Logger log = LoggerFactory.getLogger(TripMatchService.class);

  private final TripDao trips;
  private final CandidateGenerator generator;
  private final Scorer scorer;
  private final ReservationStrategy strategy;
  private final long offerTimeoutSeconds;

  /** tripId → remaining scored candidates, in order. */
  private final Map<UUID, List<Scorer.Scored>> pendingCandidates = new HashMap<>();

  public TripMatchService(TripDao trips, CandidateGenerator generator, Scorer scorer,
      ReservationStrategy strategy,
      @Value("${matching.offer-timeout-seconds:15}") long offerTimeoutSeconds) {
    this.trips = trips;
    this.generator = generator;
    this.scorer = scorer;
    this.strategy = strategy;
    this.offerTimeoutSeconds = offerTimeoutSeconds;
  }

  public record CreateResult(UUID tripId, String status, UUID offeredDriverId) {}

  public CreateResult create(UUID riderId, double pickupLat, double pickupLng,
      double dropoffLat, double dropoffLng, String vehicleType) {
    if (!trips.riderExists(riderId)) {
      throw new com.openride.common.problems.UnprocessableEntityException("unknown rider");
    }
    UUID tripId = UUID.randomUUID();
    trips.insertMatched(tripId, riderId, pickupLat, pickupLng, dropoffLat, dropoffLng, vehicleType);

    var candidates = generator.generate(pickupLat, pickupLng, vehicleType);
    var ratings = fetchRatings(candidates);
    var scored = scorer.score(candidates, pickupLat, pickupLng, ratings);

    return advance(tripId, scored);
  }

  private CreateResult advance(UUID tripId, List<Scorer.Scored> queue) {
    while (!queue.isEmpty()) {
      var next = queue.remove(0).candidate();
      if (strategy.reserve(next.driverId(), tripId)) {
        Instant expires = Instant.now().plus(Duration.ofSeconds(offerTimeoutSeconds));
        trips.setOffer(tripId, next.driverId(), expires);
        pendingCandidates.put(tripId, List.copyOf(queue));
        log.info("match offer trip={} driver={}", tripId, next.driverId());
        return new CreateResult(tripId, "MATCHING", next.driverId());
      }
      // lost the race for this candidate — fail fast to next (§3 stage 4)
    }
    expire(tripId);
    return new CreateResult(tripId, "EXPIRED", null);
  }

  /** @return true if accepted; false if declined/expired/taken (409 territory). */
  public boolean offerResponse(UUID driverId, UUID tripId, boolean accept) {
    if (!accept) {
      decline(driverId, tripId);
      return false;
    }
    if (trips.acceptIfOffered(tripId, driverId)) {
      strategy.confirmAssignment(driverId, tripId); // RESERVED → ON_TRIP (not release:
                                                    // that would re-open a busy driver)
      pendingCandidates.remove(tripId);
      return true;
    }
    return false;
  }

  private void decline(UUID driverId, UUID tripId) {
    strategy.release(driverId, tripId);
    var queue = pendingCandidates.remove(tripId);
    if (queue == null) {
      return; // already resolved
    }
    advance(tripId, new java.util.ArrayList<>(queue));
  }

  /** Timeout sweep: expired offers → next candidate or EXPIRED. */
  @Scheduled(fixedDelay = 1000)
  public void sweepExpiredOffers() {
    for (UUID tripId : trips.staleOfferTripIds(200)) {
      var row = trips.find(tripId).orElse(null);
      if (row == null || row.status() == null || !row.status().equals("MATCHING")) {
        continue;
      }
      UUID offered = row.offeredDriverId();
      if (offered != null) {
        strategy.release(offered, tripId);
      }
      var queue = pendingCandidates.remove(tripId);
      if (queue == null || queue.isEmpty()) {
        trips.expireIfStaleOffer(tripId);
        log.info("trip expired (candidates exhausted) trip={}", tripId);
      } else {
        advance(tripId, new java.util.ArrayList<>(queue));
      }
    }
  }

  public Optional<TripRow> get(UUID id) {
    return trips.find(id);
  }

  private Map<UUID, Double> fetchRatings(List<Candidate> candidates) {
    Map<UUID, Double> out = new HashMap<>();
    for (Map<String, Object> r : trips.ratingsFor(
        candidates.stream().map(Candidate::driverId).toList())) {
      out.put((UUID) r.get("id"), ((Number) r.get("rating")).doubleValue());
    }
    return out;
  }

  private void expire(UUID tripId) {
    trips.expireIfStaleOffer(tripId);
  }
}
