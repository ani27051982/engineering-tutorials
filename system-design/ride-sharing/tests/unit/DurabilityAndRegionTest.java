package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.ridesharing.outbox.NaiveTripCompletion;
import com.tutorials.ridesharing.outbox.NaiveTripCompletion.Crash;
import com.tutorials.ridesharing.outbox.OutboxRelay;
import com.tutorials.ridesharing.outbox.PaymentGateway;
import com.tutorials.ridesharing.outbox.SimulatedCrash;
import com.tutorials.ridesharing.outbox.TripDatabase;
import com.tutorials.ridesharing.outbox.TripEvent;
import com.tutorials.ridesharing.outbox.TripEventProcessor;
import com.tutorials.ridesharing.outbox.TripEventProcessor.Result;
import com.tutorials.ridesharing.pricing.SurgeSmoother;
import com.tutorials.ridesharing.region.CityRegionMap;
import com.tutorials.ridesharing.region.ReplicatedTripStore;
import com.tutorials.ridesharing.trip.TripStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Durable trips (idempotent events, the transactional outbox to payments), smoothed surge,
 * and a city's failover between regions.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class DurabilityAndRegionTest {

    private static final Instant T0 = Instant.parse("2026-12-17T18:00:00Z");

    /** The events of one ride up to the drop-off, then the completion. */
    private static List<TripEvent> rideUntilInProgress(String trip) {
        return List.of(
                new TripEvent(trip + "-e1", trip, TripStatus.REQUESTED, null, 0),
                new TripEvent(trip + "-e2", trip, TripStatus.MATCHED, "d7", 0),
                new TripEvent(trip + "-e3", trip, TripStatus.ARRIVED, null, 0),
                new TripEvent(trip + "-e4", trip, TripStatus.IN_PROGRESS, null, 0));
    }

    private static TripEvent completed(String trip) {
        return new TripEvent(trip + "-e5", trip, TripStatus.COMPLETED, null, 1_840);
    }

    // ------------------------------------------------------------ idempotent events

    @Test
    void aRedeliveredEventIsAppliedOnceAndAnIllegalOneIsRejected() {
        TripDatabase db = new TripDatabase();
        TripEventProcessor p = new TripEventProcessor(db);
        for (TripEvent e : rideUntilInProgress("t1")) {
            assertEquals(Result.APPLIED, p.apply(e));
        }
        assertEquals(Result.DUPLICATE, p.apply(rideUntilInProgress("t1").get(3)), "the queue redelivered it");
        assertEquals(Result.REJECTED, p.apply(new TripEvent("x", "t1", TripStatus.MATCHED, "d9", 0)),
                "in progress cannot go back to matched");
        assertEquals(Result.REJECTED, p.apply(new TripEvent("y", "t2", TripStatus.ARRIVED, null, 0)),
                "a trip starts with REQUESTED");
        TripDatabase.TripRow row = db.trip("t1").orElseThrow();
        assertEquals(TripStatus.IN_PROGRESS, row.status());
        assertEquals(4, row.version());
        assertEquals("d7", row.driverId());
    }

    @Test
    void aCrashInsideTheTransactionWritesNothing() {
        TripDatabase db = new TripDatabase();
        assertThrows(SimulatedCrash.class, () -> db.transaction(tx -> {
            tx.putTrip(new TripDatabase.TripRow("t1", TripStatus.REQUESTED, 1, null, 0));
            tx.markSeen("e1");
            throw new SimulatedCrash("mid-transaction");
        }));
        assertTrue(db.trip("t1").isEmpty());
        assertEquals(0, db.commits());
        assertThrows(IllegalStateException.class, () -> db.transaction(tx -> {
            tx.putTrip(new TripDatabase.TripRow("t1", TripStatus.REQUESTED, 2, null, 0));
            return null;
        }), "a version must follow the stored one (optimistic concurrency)");
    }

    // ------------------------------------------------------------ payment hand-off

    @Test
    void commitThenCallLosesTheChargeWhenTheServiceDiesInBetween() {
        TripDatabase db = new TripDatabase();
        PaymentGateway payments = new PaymentGateway(true);
        NaiveTripCompletion naive = new NaiveTripCompletion(db, payments, false);
        rideUntilInProgress("t1").forEach(e -> naive.apply(e, Crash.NONE));
        assertThrows(SimulatedCrash.class, () -> naive.apply(completed("t1"), Crash.AFTER_COMMIT));
        // The queue redelivers after the restart: the event is a duplicate, nothing charges.
        assertEquals(Result.DUPLICATE, naive.apply(completed("t1"), Crash.NONE));
        assertEquals(TripStatus.COMPLETED, db.trip("t1").orElseThrow().status());
        assertEquals(0, payments.chargesFor("t1"), "a free ride");
    }

    @Test
    void callThenCommitChargesTwiceWhenTheServiceDiesInBetween() {
        TripDatabase db = new TripDatabase();
        PaymentGateway payments = new PaymentGateway(false); // a provider without idempotency keys
        NaiveTripCompletion naive = new NaiveTripCompletion(db, payments, true);
        rideUntilInProgress("t1").forEach(e -> naive.apply(e, Crash.NONE));
        assertThrows(SimulatedCrash.class, () -> naive.apply(completed("t1"), Crash.AFTER_CHARGE));
        assertEquals(Result.APPLIED, naive.apply(completed("t1"), Crash.NONE), "the retry charges again");
        assertEquals(2, payments.chargesFor("t1"), "the rider paid twice");
    }

    @Test
    void theOutboxChargesExactlyOnceThroughACrashBetweenChargeAndMarkSent() {
        TripDatabase db = new TripDatabase();
        PaymentGateway payments = new PaymentGateway(true);
        TripEventProcessor p = new TripEventProcessor(db);
        OutboxRelay relay = new OutboxRelay(db, payments);
        rideUntilInProgress("t1").forEach(p::apply);
        assertEquals(Result.APPLIED, p.apply(completed("t1")));
        assertEquals(Result.DUPLICATE, p.apply(completed("t1")), "a redelivery adds no second row");
        assertEquals(1, db.outbox().size(), "state change and outbox row committed together");
        relay.crashAfterNextCharge();
        assertThrows(SimulatedCrash.class, relay::relayOnce);
        assertEquals(1, db.unsent().size(), "the row was never marked sent");
        assertEquals(1, relay.relayOnce(), "the restarted relay sends it again (at least once)");
        assertEquals(0, relay.relayOnce());
        assertEquals(2, payments.requests(), "two calls reached the provider");
        assertEquals(1, payments.chargesFor("t1"), "one charge: the key made the second call a no-op");
        assertEquals(1_840, payments.charges().get(0).amountCents());
    }

    // ------------------------------------------------------------ surge smoothing

    @Test
    void passThroughFollowsEveryWobbleTheSmootherDoesNot() {
        SurgeSmoother raw = SurgeSmoother.passThrough(300);
        SurgeSmoother smooth = new SurgeSmoother(0.4, 30, Duration.ofSeconds(30), 300);
        long[] samples = {100, 140, 110, 150, 120, 140, 110, 150, 120, 140};
        for (int i = 0; i < samples.length; i++) {
            raw.update("u336x", samples[i], T0.plusSeconds(5L * i));
            smooth.update("u336x", samples[i], T0.plusSeconds(5L * i));
        }
        assertEquals(9, raw.changes("u336x"), "the rider sees the price jump nine times in 45 s");
        assertTrue(smooth.changes("u336x") <= 1, "inside the band: " + smooth.changes("u336x"));
    }

    @Test
    void theSmootherFollowsARealSpikeAndHoldsEachStep() {
        SurgeSmoother smooth = new SurgeSmoother(0.4, 30, Duration.ofSeconds(30), 300);
        assertEquals(180, smooth.update("c", 300, T0), "EWMA 0.4 x 300 + 0.6 x 100 = 180: far enough, published");
        assertEquals(180, smooth.update("c", 300, T0.plusSeconds(5)), "EWMA 228, but each step holds 30 s");
        assertEquals(180, smooth.update("c", 300, T0.plusSeconds(10)));
        assertEquals(270, smooth.update("c", 300, T0.plusSeconds(35)), "EWMA 274, floored to a step of 10");
        assertEquals(270, smooth.update("c", 9_999, T0.plusSeconds(40)), "still held");
        assertEquals(300, smooth.update("c", 9_999, T0.plusSeconds(65)), "never above the cap");
        assertEquals(3, smooth.changes("c"));
        assertEquals(100, smooth.published("elsewhere"));
    }

    // ------------------------------------------------------------ regions

    @Test
    void failoverMovesTheCityLosesOnlyUnreplicatedWritesAndFencesTheOldRegion() {
        CityRegionMap regions = new CityRegionMap();
        regions.place("berlin", "eu-central", "eu-west");
        ReplicatedTripStore store = new ReplicatedTripStore("berlin", regions);
        store.write("eu-central", 1, "t1", "REQUESTED");
        store.write("eu-central", 1, "t1", "MATCHED");
        store.write("eu-central", 1, "t2", "REQUESTED");
        assertEquals(2, store.replicate(2));
        assertEquals(1, store.replicationLag());
        assertThrows(ReplicatedTripStore.FencedException.class,
                () -> store.write("eu-west", 1, "t3", "REQUESTED"), "the standby takes no writes");

        List<ReplicatedTripStore.Write> lost = store.failover();
        assertEquals(1, lost.size(), "the write still in flight is the RPO");
        assertEquals("t2", lost.get(0).tripId());
        CityRegionMap.Placement now = regions.placement("berlin");
        assertEquals("eu-west", now.home());
        assertEquals(2, now.epoch());
        assertEquals(Map.of("t1", "MATCHED"), store.trips("eu-west"));

        // The old region comes back thinking it is still home: its writes are refused.
        assertThrows(ReplicatedTripStore.FencedException.class,
                () -> store.write("eu-central", 1, "t2", "MATCHED"));
        // The phones re-send what was lost; the new home accepts it under the new epoch.
        store.write("eu-west", 2, "t2", "REQUESTED");
        assertEquals("REQUESTED", store.trips("eu-west").get("t2"));
        assertEquals(List.of("berlin"), regions.citiesIn("eu-west"));
    }
}
