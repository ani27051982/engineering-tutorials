package com.tutorials.parking.gate;

import com.tutorials.parking.alloc.Allocation;
import com.tutorials.parking.core.Garage;
import com.tutorials.parking.model.SpotSlot;
import com.tutorials.parking.model.SpotState;
import com.tutorials.parking.payment.IdempotencyStore;
import com.tutorials.parking.service.ParkingService;
import com.tutorials.parking.ticket.Ticket;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Merges a gate's offline journal into the site's state. The rules are explicit, never "last
 * writer wins":
 *
 * <ol>
 *   <li>Entry whose offline ticket the service already knows: the journal was uploaded before and
 *       only the acknowledgement was lost: {@code DUPLICATE_ENTRY_IGNORED}.</li>
 *   <li>Entry whose idempotency key the service already processed: the online request had
 *       succeeded and only its answer was lost. Keep the service's ticket, move it to the spot
 *       the driver was actually given, free the spot it had reserved: {@code DUPLICATE_ACK_LOST}.
 *       The driver holds only the offline ticket, so its id becomes an alias of the kept one.</li>
 *   <li>Entry for a plate that already has an active ticket: a misread or a re-entry. Free the
 *       spot the offline ticket named; its id becomes an alias too: {@code DUPLICATE_PLATE}.</li>
 *   <li>Entry in a spot the gate still holds by lease: turn HELD into OCCUPIED:
 *       {@code ACCEPTED}.</li>
 *   <li>Entry in a spot the gate no longer holds: give the ticket another spot and alert an
 *       attendant: {@code CONFLICT_REASSIGNED}. Entry with no spot (lease ran out): bind it to a
 *       free spot now: {@code FLOATING_BOUND}.</li>
 *   <li>Exit with a valid paid token: {@code EXITED_PREPAID}. Exit without: charge what was due
 *       at the (clock-corrected) exit time with the intent key of that ticket's next payment,
 *       so a second upload of the same journal cannot charge twice: {@code EXITED_CHARGED_LATER},
 *       or {@code DEBT_RECORDED} if the charge fails. Exit of a ticket that already left:
 *       {@code DUPLICATE_EXIT_IGNORED}. Exit of a ticket nobody has heard of (its entry gate is
 *       still offline): kept until that journal arrives: {@code UNKNOWN_TICKET}.</li>
 * </ol>
 * Gate timestamps are corrected by the clock skew measured at reconnect before they are used
 * for prices.
 *
 * @author Animesh Kumar Dubey
 */
public final class Reconciler {

    private final ParkingService service;

    /**
     * @param service the site service
     */
    public Reconciler(ParkingService service) {
        this.service = service;
    }

    /**
     * @param siteId     site
     * @param gateId     gate
     * @param entries    offline entries
     * @param exits      offline exits
     * @param skewMillis gate clock minus service clock
     * @return one report line per record
     */
    public List<Map<String, Object>> reconcile(String siteId, String gateId, List<GateController.OfflineEntry> entries,
                                               List<GateController.OfflineExit> exits, long skewMillis) {
        List<Map<String, Object>> out = new ArrayList<>();
        // In the order things happened: a car may leave and come back while the gate is offline.
        int x = 0;
        for (GateController.OfflineEntry e : entries) {
            while (x < exits.size() && exits.get(x).gateMillis() < e.gateMillis()) {
                out.add(exit(gateId, exits.get(x++), skewMillis));
            }
            out.add(entry(siteId, gateId, e, e.gateMillis() - skewMillis));
        }
        while (x < exits.size()) {
            out.add(exit(gateId, exits.get(x++), skewMillis));
        }
        return out;
    }

    private Map<String, Object> entry(String siteId, String gateId, GateController.OfflineEntry e, long at) {
        Garage g = service.garage(siteId);
        String lease = "lease:" + gateId;
        if (service.tickets().get(e.ticketId()) != null) {
            return line(e.ticketId(), "entry", "DUPLICATE_ENTRY_IGNORED", "already merged by an earlier upload");
        }
        IdempotencyStore.Stored online = service.idempotency().answer(siteId + "/" + gateId + "/entry/" + e.idemKey());
        if (online != null && online.status() == 201) {
            Ticket t = service.ticket(online.body().get("ticketId").toString());
            if (e.spot() >= 0) {
                moveToLeased(g, t, e.spot(), lease);
            }
            service.tickets().alias(e.ticketId(), t.id());
            return line(e.ticketId(), "entry", "DUPLICATE_ACK_LOST", "kept " + t.id() + " in "
                    + (t.spot() >= 0 ? g.info(t.spot()).id() : "no spot") + ", the printed ticket now opens it too");
        }
        String other = service.tickets().claimPlate(siteId, e.vehicle().plate(), e.ticketId());
        if (other != null) {
            boolean returned = e.spot() >= 0 && g.release(e.spot(), lease);
            service.tickets().alias(e.ticketId(), other);
            return line(e.ticketId(), "entry", "DUPLICATE_PLATE", "plate already on " + other
                    + ", the printed ticket now opens it too" + (returned ? ", leased spot returned" : ""));
        }
        int spot = -1;
        String resolution;
        if (e.spot() >= 0) {
            SpotSlot s = g.slot(e.spot());
            if (s.state() == SpotState.HELD && lease.equals(s.holder())
                    && g.compareAndSet(e.spot(), s, SpotState.OCCUPIED, e.ticketId())) {
                spot = e.spot();
                resolution = "ACCEPTED";
            } else {
                resolution = "CONFLICT_REASSIGNED";
            }
        } else {
            resolution = "FLOATING_BOUND";
        }
        if (spot < 0) {
            Allocation a = service.allocator().allocate(g, e.vehicle(), e.ticketId(), SpotState.OCCUPIED);
            spot = a.spot();
        }
        service.openTicket(g, gateId, e.vehicle(), spot, e.ticketId(), null, 0.0, at);
        return line(e.ticketId(), "entry", resolution, spot >= 0 ? "in " + g.info(spot).id() : "no spot left");
    }

    /** The driver parked in the leased spot, not in the one of the ticket the gate never heard of. */
    private static void moveToLeased(Garage g, Ticket t, int leased, String lease) {
        SpotSlot s = g.slot(leased);
        if (t.state().active() && s.state() == SpotState.HELD && lease.equals(s.holder())
                && g.compareAndSet(leased, s, SpotState.OCCUPIED, t.id())) {
            g.release(t.spot(), t.id());
            t.moveTo(leased);
            if (!t.state().active()) {
                g.release(leased, t.id()); // the car left while we moved it
            }
        } else {
            g.release(leased, lease); // the car is gone (or the lease was cancelled): nobody needs the spot
        }
    }

    private Map<String, Object> exit(String gateId, GateController.OfflineExit x, long skewMillis) {
        Map<String, Object> r = service.offlineExit(x.ticketId(), gateId, x.gateMillis() - skewMillis, x.paidToken(),
                x.kWh());
        return line(x.ticketId(), "exit", r.get("resolution").toString(), r.get("detail").toString());
    }

    private static Map<String, Object> line(String ticketId, String kind, String resolution, String detail) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ticketId", ticketId);
        m.put("kind", kind);
        m.put("resolution", resolution);
        m.put("detail", detail);
        return m;
    }
}
