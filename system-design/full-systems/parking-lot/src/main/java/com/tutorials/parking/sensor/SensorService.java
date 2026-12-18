package com.tutorials.parking.sensor;

import com.tutorials.parking.core.Garage;
import com.tutorials.parking.model.SpotSlot;
import com.tutorials.parking.model.SpotState;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Bay sensors (ultrasonic or magnetic, one per spot) report "car" or "no car" every 30 s.
 * They misreport: a puddle, a shopping trolley, a motorcycle at the edge of the bay. The ticket
 * system is the authority on who holds a spot; the sensors are evidence, used to catch what
 * tickets cannot see.
 *
 * <ul>
 *   <li>A reading changes nothing until {@code confirm} readings in a row agree (debounce).</li>
 *   <li>Confirmed car in a FREE spot: someone parked where the system did not send them (or
 *       tailgated in). The spot is taken OUT_OF_SERVICE so nobody else is sent there, and an
 *       attendant is alerted.</li>
 *   <li>Confirmed empty OUT_OF_SERVICE spot (held by the sensor): back to FREE.</li>
 *   <li>Confirmed empty OCCUPIED spot: the driver parked elsewhere, or the sensor is broken.
 *       The ticket keeps the spot (an alert, never a release): releasing it on sensor evidence
 *       sends the next car to a spot whose ticket is still active, and when the sensor was
 *       wrong, to a spot with a car in it.</li>
 * </ul>
 * {@code trustRaw} acts on every single reading and releases occupied spots on a "no car"
 * reading, which is the bug the failure example measures.
 *
 * @author Animesh Kumar Dubey
 */
public final class SensorService {

    /** Holder name for spots blocked by a sensor. */
    public static final String SENSOR = "sensor:unexpected-car";

    private final Garage garage;
    private final boolean trustRaw;
    private final int confirm;
    private final ConcurrentHashMap<Integer, int[]> streaks = new ConcurrentHashMap<>(); // {value, count}
    private final AtomicLong blocked = new AtomicLong();
    private final AtomicLong unblocked = new AtomicLong();
    private final AtomicLong mismatches = new AtomicLong();
    private final AtomicLong releasedBySensor = new AtomicLong();

    /**
     * @param garage   the site
     * @param trustRaw act on single readings (the bug)
     * @param confirm  readings in a row needed to confirm a change
     */
    public SensorService(Garage garage, boolean trustRaw, int confirm) {
        this.garage = garage;
        this.trustRaw = trustRaw;
        this.confirm = Math.max(1, confirm);
    }

    /**
     * One reading.
     *
     * @param spot     spot index
     * @param occupied what the sensor says
     * @return what was done: {@code pending}, {@code consistent}, {@code blocked},
     *         {@code unblocked}, {@code mismatch-alert} or {@code released}
     */
    public String reading(int spot, boolean occupied) {
        int v = occupied ? 1 : 0;
        int[] s = streaks.compute(spot, (k, old) -> old == null || old[0] != v ? new int[] {v, 1}
                : new int[] {v, old[1] + 1});
        if (!trustRaw && s[1] < confirm) {
            return "pending";
        }
        SpotSlot slot = garage.slot(spot);
        if (occupied) {
            if (slot.state() == SpotState.FREE && garage.compareAndSet(spot, slot, SpotState.OUT_OF_SERVICE, SENSOR)) {
                blocked.incrementAndGet();
                return "blocked";
            }
            return "consistent";
        }
        if (slot.state() == SpotState.OUT_OF_SERVICE && SENSOR.equals(slot.holder())) {
            if (garage.compareAndSet(spot, slot, SpotState.FREE, null)) {
                unblocked.incrementAndGet();
                return "unblocked";
            }
            return "consistent";
        }
        if (slot.state() == SpotState.OCCUPIED) {
            if (trustRaw) {
                // the bug: the sensor overrules the ticket and frees the spot
                garage.blindWrite(spot, SpotState.FREE, null);
                releasedBySensor.incrementAndGet();
                return "released";
            }
            if (s[1] == confirm) {
                mismatches.incrementAndGet();
                return "mismatch-alert";
            }
        }
        return "consistent";
    }

    /** @return spots blocked because a car was seen where none was assigned */
    public long blocked() {
        return blocked.get();
    }

    /** @return blocked spots that emptied again */
    public long unblocked() {
        return unblocked.get();
    }

    /** @return alerts for occupied spots that read empty */
    public long mismatches() {
        return mismatches.get();
    }

    /** @return occupied spots freed on sensor evidence (only with trustRaw) */
    public long releasedBySensor() {
        return releasedBySensor.get();
    }
}
