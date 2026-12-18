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
 *   <li>Entry whose idempotency key the service already processed: the online request had
 *       succeeded and only its answer was lost. Keep the service's ticket, move it to the spot
 *       the driver was actually given, free the spot it had reserved: {@code DUPLICATE_ACK_LOST}.</li>
 *   <li>Entry for a plate that already has an active ticket: a misread or a re-entry. Void the
 *       offline ticket and return its spot to the lease pool: {@code DUPLICATE_PLATE}.</li>
 *   <li>Entry in a spot the gate still holds by lease: turn HELD into OCCUPIED:
 *       {@code ACCEPTED}.</li>
 *   <li>Entry in a spot the gate no longer holds: give the ticket another spot and alert an
 *       attendant: {@code CONFLICT_REASSIGNED}. Entry with no spot (lease ran out): bind it to a
 *       free spot now: {@code FLOATING_BOUND}.</li>
 *   <li>Exit with a valid paid token: {@code EXITED_PREPAID}. Exit without: charge what was due
 *       at the (clock-corrected) exit time with the intent key of that ticket's next payment,
 *       so a second upload of the same journal cannot charge twice: {@code EXITED_CHARGED_LATER},
 *       or {@code DEBT_RECORDED} if the charge fails. Exit of a ticket that already left:
 *       {@code DUPLICATE_EXIT_IGNORED}.</li>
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
        Garage g = service.garage(siteId);
        String lease = "lease:" + gateId;
        List<Map<String, Object>> out = new ArrayList<>();
        for (GateController.OfflineEntry e : entries) {
            long at = e.gateMillis() - skewMillis;
            String scoped = siteId + "/" + gateId + "/entry/" + e.idemKey();
            IdempotencyStore.Stored online = service.idempotency().answer(scoped);
            Ticket active = service.tickets().activeFor(siteId, e.vehicle().plate());
            if (online != null && online.status() == 201) {
                Ticket t = service.ticket(online.body().get("ticketId").toString());
                if (e.spot() >= 0) {
                    SpotSlot s = g.slot(e.spot());
                    if (s.state() == SpotState.HELD && lease.equals(s.holder())
                            && g.compareAndSet(e.spot(), s, SpotState.OCCUPIED, t.id())) {
                        g.release(t.spot(), t.id());
                        t.moveTo(e.spot());
                    }
                }
                out.add(line(e.ticketId(), "entry", "DUPLICATE_ACK_LOST", "kept " + t.id() + " in "
                        + (t.spot() >= 0 ? g.info(t.spot()).id() : "no spot") + ", offline ticket voided"));
                continue;
            }
            if (active != null) {
                if (e.spot() >= 0) {
                    g.release(e.spot(), lease);
                }
                out.add(line(e.ticketId(), "entry", "DUPLICATE_PLATE", "plate already on " + active.id()
                        + ", offline ticket voided, leased spot returned"));
                continue;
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
            out.add(line(e.ticketId(), "entry", resolution, spot >= 0 ? "in " + g.info(spot).id() : "no spot left"));
        }
        for (GateController.OfflineExit x : exits) {
            long at = x.gateMillis() - skewMillis;
            Ticket t = service.tickets().get(x.ticketId());
            if (t == null) {
                out.add(line(x.ticketId(), "exit", "UNKNOWN_TICKET", "billed by plate from the camera"));
                continue;
            }
            Map<String, Object> r = service.offlineExit(t, gateId, at, x.paidToken());
            out.add(line(x.ticketId(), "exit", r.get("resolution").toString(), r.get("detail").toString()));
        }
        return out;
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
