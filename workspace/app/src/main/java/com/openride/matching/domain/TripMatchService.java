package com.openride.matching.domain;

import com.openride.matching.infra.TripDao;
import com.openride.matching.infra.TripDao.TripRow;
import com.openride.matching.reservation.ReservationStrategy;
import com.openride.realtime.infra.LocationStore;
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
  private final LocationStore locationStore;
  private final com.openride.trip.fsm.TransitService fsmTransit;
  private final org.springframework.transaction.support.TransactionTemplate txTemplate;
  private final com.openride.common.events.OutboxWriter outbox;
  private final long offerTimeoutSeconds;

  /** tripId → remaining scored candidates, in order. */
  private final Map<UUID, List<Scorer.Scored>> pendingCandidates = new HashMap<>();

  public TripMatchService(TripDao trips, CandidateGenerator generator, Scorer scorer,
      ReservationStrategy strategy, LocationStore locationStore,
      com.openride.trip.fsm.TransitService fsmTransit,
      org.springframework.transaction.support.TransactionTemplate txTemplate,
      com.openride.common.events.OutboxWriter outbox,
      @Value("${matching.offer-timeout-seconds:15}") long offerTimeoutSeconds) {
    this.trips = trips;
    this.generator = generator;
    this.scorer = scorer;
    this.strategy = strategy;
    this.locationStore = locationStore;
    this.fsmTransit = fsmTransit;
    this.txTemplate = txTemplate;
    this.outbox = outbox;
    this.offerTimeoutSeconds = offerTimeoutSeconds;
  }

  /** Hot state must agree with Postgres or candidates lie (F-040-10). */
  private void markHot(UUID driverId, boolean available) {
    try {
      locationStore.setAvailability(driverId, available);
    } catch (RuntimeException e) {
      log.warn("hot-state availability flip failed for {}: {}", driverId, e.toString());
    }
  }

  public record CreateResult(UUID tripId, String status, UUID offeredDriverId) {}

  public CreateResult create(UUID riderId, double pickupLat, double pickupLng,
      double dropoffLat, double dropoffLng, String vehicleType) {
    UUID tripId = UUID.randomUUID();
    try {
      // guide 070 / A-712: creation and its trip.requested outbox row commit
      // atomically — the business transition + outbox insert are ONE tx.
      txTemplate.executeWithoutResult(status -> {
        trips.insertRequested(tripId, riderId, pickupLat, pickupLng, dropoffLat, dropoffLng,
            vehicleType);
        var env = com.openride.common.events.Envelopes.create(
            "trip.requested", "trip_" + tripId, java.util.Map.of());
        outbox.insert(env, "trip_" + tripId);
      });
    } catch (org.springframework.dao.DataIntegrityViolationException e) {
      // FK to users failed == unknown rider; saves a SELECT round-trip per create
      throw new com.openride.common.problems.UnprocessableEntityException("unknown rider");
    }
    fsmTransit.transit(tripId, com.openride.trip.fsm.TripStatus.MATCHING, "SYSTEM",
        "create-" + tripId);

    var candidates = generator.generate(pickupLat, pickupLng, vehicleType);
    // ratings usually ride in the hot state (A-415); DB fallback only for
    // candidates whose hash predates the rating field
    var missing = candidates.stream().filter(c -> c.rating() == null)
        .map(Candidate::driverId).toList();
    Map<UUID, Double> ratings = missing.isEmpty()
        ? new HashMap<>()
        : fetchRatings(missing);
    for (Candidate c : candidates) {
      if (c.rating() != null) ratings.putIfAbsent(c.driverId(), c.rating());
    }
    var scored = scorer.score(candidates, pickupLat, pickupLng, ratings);

    return advance(tripId, scored);
  }

  private CreateResult advance(UUID tripId, List<Scorer.Scored> scored) {
    // scored may be immutable (Stream.toList) — consume a mutable copy
    java.util.ArrayList<Scorer.Scored> queue = new java.util.ArrayList<>(scored);
    while (!queue.isEmpty()) {
      var next = queue.remove(0).candidate();
      if (strategy.reserve(next.driverId(), tripId)) {
        markHot(next.driverId(), false);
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
    boolean accepted = fsmTransit.transitGuarded(tripId,
        com.openride.trip.fsm.TripStatus.DRIVER_ASSIGNED, driverId, "DRIVER",
        "accept-" + tripId, "offered_driver_id = ? AND offer_expires_at > now()", driverId);
    if (accepted) {
      strategy.confirmAssignment(driverId, tripId); // RESERVED → ON_TRIP (not release:
                                                    // that would re-open a busy driver)
      pendingCandidates.remove(tripId);
      return true;
    }
    return false;
  }

  private void decline(UUID driverId, UUID tripId) {
    strategy.release(driverId, tripId);
    markHot(driverId, true);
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
        markHot(offered, true);
      }
      var queue = pendingCandidates.remove(tripId);
      if (queue == null || queue.isEmpty()) {
        expireQuietly(tripId);
        log.info("trip expired (candidates exhausted) trip={}", tripId);
      } else {
        advance(tripId, new java.util.ArrayList<>(queue));
      }
    }
  }

  public Optional<TripRow> get(UUID id) {
    return trips.find(id);
  }

  private boolean expireQuietly(UUID tripId) {
    try {
      return fsmTransit.transitGuarded(tripId, com.openride.trip.fsm.TripStatus.EXPIRED,
          null, "SYSTEM", "expire-" + tripId + "-" + UUID.randomUUID(),
          "(offer_expires_at IS NULL OR offer_expires_at <= now())");
    } catch (com.openride.trip.fsm.IllegalTransitionException e) {
      return false;
    }
  }

  private Map<UUID, Double> fetchRatings(List<UUID> ids) {
    Map<UUID, Double> out = new HashMap<>();
    for (Map<String, Object> r : trips.ratingsFor(ids)) {
      out.put((UUID) r.get("id"), ((Number) r.get("rating")).doubleValue());
    }
    return out;
  }

  private void expire(UUID tripId) {
    expireQuietly(tripId);
  }
}
