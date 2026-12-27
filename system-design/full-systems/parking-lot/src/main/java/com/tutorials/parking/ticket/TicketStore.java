package com.tutorials.parking.ticket;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Tickets by id, plus the uniqueness rule "one active ticket per plate per site" (in SQL a
 * partial unique index on {@code (site_id, plate) WHERE state IN active states}).
 *
 * @author Animesh Kumar Dubey
 */
public final class TicketStore {

    private final ConcurrentHashMap<String, Ticket> byId = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> activeByPlate = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> aliases = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, AtomicLong> sequences = new ConcurrentHashMap<>();

    /**
     * @param siteId site
     * @return a new ticket id such as {@code s1-T000042}
     */
    public String newId(String siteId) {
        long n = sequences.computeIfAbsent(siteId, s -> new AtomicLong()).incrementAndGet();
        return String.format("%s-T%06d", siteId, n);
    }

    /**
     * Claims the plate for a ticket that is about to be issued.
     *
     * @param siteId   site
     * @param plate    plate
     * @param ticketId the new ticket
     * @return null if claimed, else the id of the ticket that already holds the plate
     */
    public String claimPlate(String siteId, String plate, String ticketId) {
        return activeByPlate.putIfAbsent(siteId + "/" + plate, ticketId);
    }

    /**
     * Releases the plate when its ticket exits or is voided.
     *
     * @param siteId   site
     * @param plate    plate
     * @param ticketId the ticket that held it
     */
    public void releasePlate(String siteId, String plate, String ticketId) {
        activeByPlate.remove(siteId + "/" + plate, ticketId);
    }

    /**
     * @param siteId site
     * @param plate  plate
     * @return the active ticket for the plate, or null
     */
    public Ticket activeFor(String siteId, String plate) {
        String id = activeByPlate.get(siteId + "/" + plate);
        return id == null ? null : byId.get(id);
    }

    /**
     * @param t ticket to store
     */
    public void put(Ticket t) {
        byId.put(t.id(), t);
    }

    /**
     * Makes a second printed ticket open the same ticket: the driver of a merged offline entry
     * holds only the offline ticket and must be able to pay and leave with it.
     *
     * @param printedId the id on the driver's paper
     * @param ticketId  the ticket it stands for
     */
    public void alias(String printedId, String ticketId) {
        aliases.put(printedId, ticketId);
    }

    /**
     * @param id ticket id, or the id of an offline ticket that was merged into another one
     * @return the ticket or null
     */
    public Ticket get(String id) {
        Ticket t = byId.get(id);
        if (t != null) {
            return t;
        }
        String kept = aliases.get(id);
        return kept == null ? null : byId.get(kept);
    }

    /** @return every ticket */
    public Collection<Ticket> all() {
        return byId.values();
    }

    /**
     * @param siteId site
     * @return active tickets of a site
     */
    public List<Ticket> active(String siteId) {
        List<Ticket> out = new ArrayList<>();
        for (Ticket t : byId.values()) {
            if (t.siteId().equals(siteId) && t.state().active()) {
                out.add(t);
            }
        }
        return out;
    }
}
