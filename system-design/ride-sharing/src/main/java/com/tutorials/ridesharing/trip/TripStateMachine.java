package com.tutorials.ridesharing.trip;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * The allowed transitions, in one table (example 4).
 *
 * <pre>
 *   REQUESTED   -> MATCHED | CANCELLED
 *   MATCHED     -> ARRIVED | REQUESTED (driver declined, find another) | CANCELLED
 *   ARRIVED     -> IN_PROGRESS | CANCELLED (rider no-show)
 *   IN_PROGRESS -> COMPLETED
 *   COMPLETED, CANCELLED: final
 * </pre>
 * Keeping the rules in data rather than scattered {@code if}s means every endpoint is
 * checked the same way, and a retried "complete" cannot run twice: the second call finds
 * the trip already {@code COMPLETED} and is rejected instead of charging again.
 *
 * @author Animesh Kumar Dubey
 */
public final class TripStateMachine {

    private static final Map<TripStatus, Set<TripStatus>> ALLOWED = new EnumMap<>(TripStatus.class);

    static {
        ALLOWED.put(TripStatus.REQUESTED, EnumSet.of(TripStatus.MATCHED, TripStatus.CANCELLED));
        ALLOWED.put(TripStatus.MATCHED, EnumSet.of(TripStatus.ARRIVED, TripStatus.REQUESTED, TripStatus.CANCELLED));
        ALLOWED.put(TripStatus.ARRIVED, EnumSet.of(TripStatus.IN_PROGRESS, TripStatus.CANCELLED));
        ALLOWED.put(TripStatus.IN_PROGRESS, EnumSet.of(TripStatus.COMPLETED));
        ALLOWED.put(TripStatus.COMPLETED, EnumSet.noneOf(TripStatus.class));
        ALLOWED.put(TripStatus.CANCELLED, EnumSet.noneOf(TripStatus.class));
    }

    private TripStateMachine() {
    }

    /**
     * @param from current state
     * @param to   requested state
     * @return true if the table allows it
     */
    public static boolean canMove(TripStatus from, TripStatus to) {
        return ALLOWED.get(from).contains(to);
    }

    /**
     * @param from a state
     * @return the states it may move to
     */
    public static Set<TripStatus> next(TripStatus from) {
        return EnumSet.copyOf(ALLOWED.get(from).isEmpty() ? EnumSet.noneOf(TripStatus.class) : ALLOWED.get(from));
    }
}
