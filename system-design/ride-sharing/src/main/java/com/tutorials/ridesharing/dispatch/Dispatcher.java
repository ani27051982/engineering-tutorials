package com.tutorials.ridesharing.dispatch;

import com.tutorials.ridesharing.index.DriverIndex;
import com.tutorials.ridesharing.index.NearbyDriver;
import com.tutorials.ridesharing.index.SearchResult;
import com.tutorials.ridesharing.trip.IllegalTransitionException;
import com.tutorials.ridesharing.trip.Trip;
import com.tutorials.ridesharing.trip.TripStatus;
import java.time.Clock;
import java.util.Optional;
import java.util.Set;

/**
 * Matches a requested trip to the nearest available driver (example 3).
 *
 * <ol>
 *   <li>Search the index for the {@code candidates} nearest drivers that are available
 *       and have not declined this trip.</li>
 *   <li>Try to reserve them in order of distance; the first {@link DriverRegistry#tryReserve}
 *       that succeeds wins. A failure means another rider reserved that driver after our
 *       search: move on to the next candidate rather than give up.</li>
 *   <li>Record the driver and ETA on the trip and move it to {@code MATCHED}, in one step
 *       ({@link Trip#match}). If the trip was cancelled or matched by another request
 *       meanwhile, that step fails and only the driver reserved here is released, so a
 *       cancelled trip never keeps a driver and a matched one never loses its driver.</li>
 * </ol>
 * Nearest by straight line is a simplification: production dispatch ranks by road ETA
 * and often batches several riders and drivers to minimise total wait.
 *
 * @author Animesh Kumar Dubey
 */
public final class Dispatcher {

    /** How many search rounds to run when every candidate was taken by others. */
    private static final int MAX_SEARCHES = 3;

    private final DriverIndex index;
    private final DriverRegistry registry;
    private final EtaEstimator eta;
    private final Clock clock;
    private final int candidates;
    private final long maxPickupMetres;

    /**
     * @param index           driver locations
     * @param registry        driver status and reservations
     * @param eta             road model for the ETA
     * @param clock           injected clock (transition times)
     * @param candidates      how many nearest drivers to try per search
     * @param maxPickupMetres drivers farther than this are not offered the trip
     */
    public Dispatcher(DriverIndex index, DriverRegistry registry, EtaEstimator eta, Clock clock, int candidates,
                      long maxPickupMetres) {
        if (candidates < 1) {
            throw new IllegalArgumentException("candidates must be >= 1");
        }
        this.index = index;
        this.registry = registry;
        this.eta = eta;
        this.clock = clock;
        this.candidates = candidates;
        this.maxPickupMetres = maxPickupMetres;
    }

    /**
     * Tries to match a trip that is in {@code REQUESTED}.
     *
     * @param trip the trip
     * @return the match, or empty if no available driver is within range
     * @throws IllegalTransitionException if the trip is not waiting for a driver
     */
    public Optional<Match> match(Trip trip) {
        if (trip.status() != TripStatus.REQUESTED) {
            throw new IllegalTransitionException(trip.id(), trip.status(), TripStatus.MATCHED);
        }
        Set<String> declined = trip.declinedBy();
        int attempts = 0;
        for (int search = 0; search < MAX_SEARCHES; search++) {
            SearchResult result = index.nearest(trip.pickup(), candidates,
                    id -> registry.isAvailable(id) && !declined.contains(id), maxPickupMetres);
            if (result.drivers().isEmpty()) {
                return Optional.empty();
            }
            for (NearbyDriver candidate : result.drivers()) {
                attempts++;
                if (!registry.tryReserve(candidate.driverId(), trip.id())) {
                    continue; // taken between our search and now
                }
                long seconds = eta.etaSeconds(candidate.distanceMetres());
                try {
                    trip.match(candidate.driverId(), candidate.distanceMetres(), seconds, clock.instant());
                } catch (IllegalTransitionException overtaken) { // cancelled, or matched by another request
                    registry.release(candidate.driverId(), trip.id());
                    throw overtaken;
                }
                return Optional.of(new Match(candidate.driverId(), candidate.distanceMetres(), seconds,
                        result.rings(), result.cellsScanned(), attempts));
            }
        }
        return Optional.empty();
    }
}
