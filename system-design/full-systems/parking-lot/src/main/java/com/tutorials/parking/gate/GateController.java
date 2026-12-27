package com.tutorials.parking.gate;

import com.tutorials.parking.core.Clock;
import com.tutorials.parking.core.FitRules;
import com.tutorials.parking.model.Vehicle;
import com.tutorials.parking.service.ParkingService;
import com.tutorials.parking.service.Response;
import com.tutorials.parking.ticket.PaidToken;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The computer in a gate. Online it forwards every car to the site service. When its network
 * drops it keeps working on its own, from three things it prepared while online:
 *
 * <ul>
 *   <li>a <b>spot lease</b>: a few spots the service HELD for this gate, which it hands out
 *       itself, so an offline ticket still names a spot nobody else can be given;</li>
 *   <li>a <b>ticket id space</b> of its own ({@code site-gate-start-OFFn}), so its ids can never
 *       collide with the service's, nor with those it printed before a restart: the counter
 *       starts again at 1, the start time does not;</li>
 *   <li>the <b>paid-token key</b>, so an exit gate can verify "paid until" on a ticket without
 *       asking anyone.</li>
 * </ul>
 * Everything it does offline goes into a journal, uploaded on reconnect and merged by the
 * {@link Reconciler}. Lease and journal live in memory here; a real gate writes both to its disk
 * before it opens the barrier, because a restart would lose them.
 *
 * @author Animesh Kumar Dubey
 */
public final class GateController {

    /**
     * A ticket issued offline.
     *
     * @param ticketId   offline ticket id
     * @param vehicle    vehicle
     * @param spot       leased spot handed out, or -1 if no leased spot was left that fits (floating)
     * @param gateMillis gate clock at entry
     * @param idemKey    the idempotency key the gate used (or would have used) online
     */
    public record OfflineEntry(String ticketId, Vehicle vehicle, int spot, long gateMillis, String idemKey) {
    }

    /**
     * A car let out offline.
     *
     * @param ticketId   ticket
     * @param gateMillis gate clock at exit
     * @param paidToken  paid token read from the ticket, or null
     * @param kWh        charging energy reported at the gate (0 if none)
     */
    public record OfflineExit(String ticketId, long gateMillis, String paidToken, double kWh) {
        /**
         * A car that did not charge.
         *
         * @param ticketId   ticket
         * @param gateMillis gate clock at exit
         * @param paidToken  paid token, or null
         */
        public OfflineExit(String ticketId, long gateMillis, String paidToken) {
            this(ticketId, gateMillis, paidToken, 0);
        }
    }

    private final ParkingService service;
    private final String siteId;
    private final String gateId;
    private final Clock gateClock;
    private final int leaseSize;
    private final PaidToken tokens;
    private final Deque<Integer> lease = new ArrayDeque<>();
    private final List<OfflineEntry> entries = new ArrayList<>();
    private final List<OfflineExit> exits = new ArrayList<>();
    private final String startId;
    private boolean online = true;
    private int offlineSeq;

    /**
     * @param service   the site service (reachable only while online)
     * @param siteId    site
     * @param gateId    gate
     * @param gateClock the gate's own clock (may be skewed)
     * @param leaseSize spots to keep leased
     * @param tokens    paid-token verifier with the site key
     */
    public GateController(ParkingService service, String siteId, String gateId, Clock gateClock, int leaseSize,
                          PaidToken tokens) {
        this.service = service;
        this.siteId = siteId;
        this.gateId = gateId;
        this.gateClock = gateClock;
        this.leaseSize = leaseSize;
        this.tokens = tokens;
        this.startId = Long.toString(gateClock.nowMillis() / 1000, 36);
    }

    /** Tops the lease up to its size (online only). */
    public void refreshLease() {
        if (online && lease.size() < leaseSize) {
            lease.addAll(service.leaseSpots(siteId, gateId, leaseSize - lease.size()));
        }
    }

    /** The network drops. */
    public void goOffline() {
        online = false;
    }

    /** @return whether the gate can reach the service */
    public boolean online() {
        return online;
    }

    /** @return leased spots not handed out yet */
    public int leaseLeft() {
        return lease.size();
    }

    /**
     * A car at the gate.
     *
     * @param v       vehicle
     * @param idemKey the gate's key for this car
     * @return the service's answer online; a local ticket offline (status 201, {@code offline: true})
     */
    public Response enter(Vehicle v, String idemKey) {
        if (online) {
            return service.enter(siteId, gateId, v, null, idemKey);
        }
        return issueOffline(v, idemKey);
    }

    /**
     * The request reaches the service and succeeds, but the answer is lost and the link drops:
     * the gate cannot know, so it issues an offline ticket for the same car, with the same key.
     *
     * @param v       vehicle
     * @param idemKey key
     * @return the offline ticket the driver gets
     */
    public Response enterAckLost(Vehicle v, String idemKey) {
        service.enter(siteId, gateId, v, null, idemKey); // processed, answer lost
        online = false;
        return issueOffline(v, idemKey);
    }

    private Response issueOffline(Vehicle v, String idemKey) {
        String id = siteId + "-" + gateId + "-" + startId + "-OFF" + (++offlineSeq);
        int spot = takeLeased(v);
        entries.add(new OfflineEntry(id, v, spot, gateClock.nowMillis(), idemKey));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ticketId", id);
        m.put("offline", true);
        m.put("spot", spot >= 0 ? service.garage(siteId).info(spot).id() : "any free spot");
        return new Response(201, m);
    }

    /** The first leased spot this vehicle fits, or -1: the lease holds car bays, and a van needs a large one. */
    private int takeLeased(Vehicle v) {
        for (Iterator<Integer> it = lease.iterator(); it.hasNext();) {
            int spot = it.next();
            if (FitRules.fits(v, service.garage(siteId).info(spot).type())) {
                it.remove();
                return spot;
            }
        }
        return -1;
    }

    /**
     * A car at an exit gate while offline (online exits go to the service directly).
     *
     * @param ticketId  ticket
     * @param paidToken token printed by the pay station, or null
     * @return {@code OPEN_PAID} (token verified locally) or {@code OPEN_BILL_LATER}
     */
    public String exitOffline(String ticketId, String paidToken) {
        return exitOffline(ticketId, paidToken, 0);
    }

    /**
     * An electric car at an exit gate while offline.
     *
     * @param ticketId  ticket
     * @param paidToken token printed by the pay station, or null
     * @param kWh       charging energy the gate was told, billed with the stay on reconnect
     * @return {@code OPEN_PAID} or {@code OPEN_BILL_LATER}
     */
    public String exitOffline(String ticketId, String paidToken, double kWh) {
        exits.add(new OfflineExit(ticketId, gateClock.nowMillis(), paidToken, kWh));
        return tokens.valid(ticketId, paidToken, gateClock.nowMillis()) ? "OPEN_PAID" : "OPEN_BILL_LATER";
    }

    /**
     * The link is back: upload the journal and merge it.
     *
     * @param skewMillis how far the gate clock is ahead of the service clock (measured at reconnect)
     * @return what the reconciler did with each record
     */
    public List<Map<String, Object>> reconnect(long skewMillis) {
        online = true;
        List<Map<String, Object>> report = new Reconciler(service).reconcile(siteId, gateId, entries, exits, skewMillis);
        entries.clear();
        exits.clear();
        refreshLease();
        return report;
    }

    /** @return journal entries not uploaded yet */
    public List<OfflineEntry> pendingEntries() {
        return List.copyOf(entries);
    }
}
