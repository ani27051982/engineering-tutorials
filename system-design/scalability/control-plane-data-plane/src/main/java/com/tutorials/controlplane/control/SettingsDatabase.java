package com.tutorials.controlplane.control;

import com.tutorials.controlplane.settings.Group;
import com.tutorials.controlplane.settings.Rules;
import com.tutorials.controlplane.settings.Settings;
import com.tutorials.controlplane.support.TimeSource;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;

/**
 * The database of the admin system: all versions of the settings, which group of servers should
 * have which one, and the lease of the publisher. Every method is one transaction. It lives in
 * memory here; it survives a crash of the servers around it, but not the end of the process.
 *
 * @author Animesh Kumar Dubey
 */
public final class SettingsDatabase {

    /** Older versions are forgotten. */
    static final int KEPT = 100;
    /** At most this many numbers are left out at once. Numbers only grow, so a slip of the hand cannot be undone. */
    static final long MAX_SKIP = 1_000_000;

    /**
     * One version. It never changes once it is written.
     *
     * @param number        its number
     * @param settings      the content
     * @param bigDeletionAt the last version up to this one in which an operator confirmed a big deletion
     * @param author        who made it
     * @param note          why
     * @param at            when
     */
    public record Version(long number, Settings settings, long bigDeletionAt, String author, String note, long at) {
    }

    /**
     * The right to publish.
     *
     * @param term grows whenever the right goes to somebody else, so an old holder can be told from a new one
     * @param until when it ends, on the clock of the database
     */
    public record Lease(long term, long until) {
    }

    private final TimeSource clock;
    private final TreeMap<Long, Version> versions = new TreeMap<>();
    private long next;
    private long first;
    private long rest;
    private long firstSince;
    private long lastDraft;
    private int mostCustomers;
    private int mostRoutes;
    private String holder = "";
    private Lease lease = new Lease(0, 0);

    /**
     * Creates the database with a first version.
     *
     * @param initial version 1, for all servers
     * @param clock   the clock of the database; leases are measured with it and with no other
     */
    public SettingsDatabase(Settings initial, TimeSource clock) {
        this.clock = clock;
        versions.put(1L, new Version(1, initial, 0, "setup", "the first version", clock.nowMs()));
        next = 2;
        first = 1;
        rest = 1;
        measure(initial, true);
    }

    /**
     * Writes a new version, if nobody else has done so since the caller looked.
     *
     * @param expected        the newest version that the caller has seen
     * @param settings        the content
     * @param confirmDeletion whether an operator has confirmed that a lot is to go
     * @param everywhere      true for all servers at once, false for the first group
     * @param author          who
     * @param note            why
     * @return the new version
     * @throws Rejected with 409 if there is a newer version, or if the one before is still being tried out
     */
    public synchronized Version commit(long expected, Settings settings, boolean confirmDeletion, boolean everywhere,
                                       String author, String note) {
        Version newest = newest();
        if (newest.number() != expected) {
            throw new Rejected(409, "stale", "the newest version is " + newest.number() + ", this change was made for "
                    + expected);
        }
        if (first != rest && !everywhere) {
            throw new Rejected(409, "release_running", "version " + first + " is still at the first group");
        }
        Version v = new Version(next++, settings, confirmDeletion ? next - 1 : newest.bigDeletionAt(), author, note,
                clock.nowMs());
        versions.put(v.number(), v);
        measure(settings, confirmDeletion);
        first = v.number();
        firstSince = v.at();
        if (everywhere) {
            rest = first;
        }
        while (versions.size() > KEPT) {
            versions.pollFirstEntry();
        }
        return v;
    }

    private void measure(Settings s, boolean fromHereOn) {
        mostCustomers = Math.max(fromHereOn ? 0 : mostCustomers, s.customers().size());
        mostRoutes = Math.max(fromHereOn ? 0 : mostRoutes, s.routes().size());
    }

    /**
     * Whether some server may refuse these settings because too much would be gone. It is not enough to look at the
     * version before: a server may have missed that one, and compares with an older one that had more in it.
     *
     * @param next the new settings
     * @return the problem, or null; measured against the most entries since the last confirmed deletion
     */
    public synchronized String shrunk(Settings next) {
        return Rules.shrunk(mostCustomers, mostRoutes, next);
    }

    /**
     * Gives a number to a draft. The drafts are in the memory of the admin system, but their numbers come from here:
     * after a restart, number 1 must not mean the draft of somebody else.
     *
     * @return a number that no other draft has
     */
    public synchronized long nextDraft() {
        return ++lastDraft;
    }

    /**
     * Gives the version of the first group to all servers.
     *
     * @param number the version that the caller means
     * @throws Rejected with 409 if it is not the one being tried out
     */
    public synchronized void promote(long number) {
        if (first == rest || first != number) {
            throw new Rejected(409, "stale", "version " + number + " is not being tried out");
        }
        rest = first;
    }

    /**
     * Leaves out some version numbers. Needed after the database came back from a backup and is
     * behind what the servers already have.
     *
     * @param number the next version gets a number above this one
     * @throws Rejected with 422 if that is more than a million numbers away
     */
    public synchronized void skipTo(long number) {
        if (number > next + MAX_SKIP) {
            throw new Rejected(422, "too_far", "the next version is " + next + ", and at most " + MAX_SKIP
                    + " numbers can be left out at once");
        }
        next = Math.max(next, number + 1);
    }

    /** @return the newest version */
    public synchronized Version newest() {
        return versions.lastEntry().getValue();
    }

    /**
     * Finds a version.
     *
     * @param number its number
     * @return the version
     * @throws Rejected with 404 if it never was, or is forgotten
     */
    public synchronized Version version(long number) {
        Version v = versions.get(number);
        if (v == null) {
            throw new Rejected(404, "unknown_version", "there is no version " + number);
        }
        return v;
    }

    /** @return all versions that are kept, oldest first */
    public synchronized List<Version> all() {
        return List.copyOf(versions.values());
    }

    /**
     * What a group of servers should have.
     *
     * @param group the group
     * @return the version
     */
    public synchronized Version wanted(Group group) {
        return version(group == Group.FIRST ? first : rest);
    }

    /** @return since when the first group has a version that the others do not have; empty if there is none */
    public synchronized Optional<Long> tryingOutSince() {
        return first == rest ? Optional.empty() : Optional.of(firstSince);
    }

    /**
     * Asks for the right to publish, or keeps it.
     *
     * @param who   the publisher; every start of a process needs a new name
     * @param ttlMs how long the right is needed
     * @return the lease, empty if somebody else has it
     */
    public synchronized Optional<Lease> lease(String who, long ttlMs) {
        long now = clock.nowMs();
        boolean mine = holder.equals(who);
        if (!mine && now < lease.until()) {
            return Optional.empty();
        }
        lease = new Lease(mine ? lease.term() : lease.term() + 1, now + ttlMs);
        holder = who;
        return Optional.of(lease);
    }

    /**
     * Whether a pointer was written under a lease that this database knows nothing of. That happens when it came back
     * from a backup. The present lease then gets a higher term, or no publisher could ever move the pointer again.
     *
     * @param term the term in the pointer
     * @return true if no lease of this database had such a high term
     */
    public synchronized boolean behind(long term) {
        if (term <= lease.term()) {
            return false;
        }
        // The pointer is not signed. A term from far away was not written by a publisher of ours.
        if (term - lease.term() <= MAX_SKIP) {
            lease = new Lease(term + 1, lease.until());
        }
        return true;
    }
}
