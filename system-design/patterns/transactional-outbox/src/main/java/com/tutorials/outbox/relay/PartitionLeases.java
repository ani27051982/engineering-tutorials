package com.tutorials.outbox.relay;

import com.tutorials.outbox.store.ConflictException;
import com.tutorials.outbox.store.Database;
import com.tutorials.outbox.store.Transaction;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * Which relay polls which outbox partition, kept in two tables of the same database (so no
 * ZooKeeper or Kafka group coordinator is needed):
 * <ul>
 *   <li>{@code relay_members}: relay id to last heartbeat. A relay that has not
 *       heartbeated for {@code memberTtlMs} is considered dead.</li>
 *   <li>{@code relay_partitions}: partition to owner, lease end and epoch. A lease must be
 *       renewed by the owner's heartbeat; an expired lease is free for anyone.</li>
 * </ul>
 * Each heartbeat (one transaction) renews the caller's leases, gives up partitions above
 * its fair share ({@code ceil(partitions / live relays)}), and takes free or expired ones up
 * to that share, lowest partition first. So a crashed relay's partitions move to the
 * survivors once its leases expire, and a new relay gets partitions as the others shed
 * their surplus: a cooperative rebalance, one heartbeat at a time.
 *
 * <p>Ownership keeps relays from all scanning all partitions (less database load, no claim
 * contention). It is not what keeps events safe: during a handover two relays may briefly
 * poll the same partition, and the per-row claims of {@link PollingRelay} still stop them
 * from publishing the same row at the same time.
 *
 * @author Animesh Kumar Dubey
 */
public final class PartitionLeases {

    /** Members table. */
    public static final String MEMBERS = "relay_members";
    /** Partition leases table. */
    public static final String LEASES = "relay_partitions";

    /**
     * A partition lease.
     *
     * @param partition    the partition
     * @param owner        owning relay, or null
     * @param leaseUntilMs expiry
     * @param epoch        incremented on every change of owner
     */
    public record Lease(int partition, String owner, long leaseUntilMs, long epoch) {
    }

    /**
     * A relay's last heartbeat.
     *
     * @param relayId    relay id
     * @param lastSeenMs last heartbeat time
     */
    public record Member(String relayId, long lastSeenMs) {
    }

    private final Database db;
    private final int partitions;
    private final long leaseMs;
    private final long memberTtlMs;
    private long ownerChanges;

    /**
     * Creates the coordinator.
     *
     * @param db          the database holding the two tables
     * @param partitions  outbox partitions
     * @param leaseMs     partition lease length
     * @param memberTtlMs a relay is dead after this long without a heartbeat
     */
    public PartitionLeases(Database db, int partitions, long leaseMs, long memberTtlMs) {
        this.db = db;
        this.partitions = partitions;
        this.leaseMs = leaseMs;
        this.memberTtlMs = memberTtlMs;
    }

    private static String key(int partition) {
        return String.format("%04d", partition);
    }

    /**
     * Registers a relay without taking partitions (start every relay with this, then
     * heartbeat, so the first one does not grab every partition only to give most back).
     *
     * @param relayId relay id
     */
    public void join(String relayId) {
        Transaction tx = db.begin();
        tx.put(MEMBERS, relayId, new Member(relayId, db.clock().millis()));
        tx.commit();
    }

    /**
     * Renews, sheds and takes partitions for one relay.
     *
     * @param relayId relay id
     * @return the partitions it owns afterwards, ascending (unchanged if another relay's
     *         heartbeat raced this one; it simply tries again next time)
     */
    public List<Integer> heartbeat(String relayId) {
        long now = db.clock().millis();
        Transaction tx = db.begin();
        try {
            tx.put(MEMBERS, relayId, new Member(relayId, now));
            TreeSet<String> live = new TreeSet<>();
            live.add(relayId);
            tx.scan(MEMBERS, "", "\uffff", (k, v, locked) -> {
                if (((Member) v).lastSeenMs() > now - memberTtlMs) {
                    live.add(k);
                }
                return true;
            });
            int fair = (partitions + live.size() - 1) / live.size();
            List<Integer> owned = new ArrayList<>();
            Map<Integer, Lease> leases = new LinkedHashMap<>();
            Map<Integer, Long> versions = new LinkedHashMap<>();
            for (int p = 0; p < partitions; p++) {
                // The version first: if another relay commits in between, we hold the new lease with
                // the old version and the commit is refused. The other way round it would pass and
                // overwrite a lease this relay never saw.
                versions.put(p, tx.version(LEASES, key(p)));
                Lease l = (Lease) tx.get(LEASES, key(p));
                leases.put(p, l);
                if (l != null && relayId.equals(l.owner()) && l.leaseUntilMs() > now) {
                    owned.add(p);
                }
            }
            int changes = 0;
            while (owned.size() > fair) {
                int p = owned.remove(owned.size() - 1);
                Lease l = leases.get(p);
                tx.putIfVersion(LEASES, key(p), new Lease(p, null, 0, l.epoch()), versions.get(p));
                changes++;
            }
            for (int p : owned) {
                Lease l = leases.get(p);
                tx.putIfVersion(LEASES, key(p), new Lease(p, relayId, now + leaseMs, l.epoch()), versions.get(p));
            }
            for (int p = 0; p < partitions && owned.size() < fair; p++) {
                Lease l = leases.get(p);
                boolean free = l == null || l.owner() == null || l.leaseUntilMs() <= now;
                if (free) {
                    long epoch = l == null ? 1 : l.epoch() + 1;
                    tx.putIfVersion(LEASES, key(p), new Lease(p, relayId, now + leaseMs, epoch), versions.get(p));
                    owned.add(p);
                    changes++;
                }
            }
            tx.commit();
            synchronized (this) {
                ownerChanges += changes;
            }
            owned.sort(null);
            return owned;
        } catch (ConflictException raced) {
            return owned(relayId);
        } finally {
            tx.abort();
        }
    }

    /**
     * @param relayId relay id
     * @return partitions it holds an unexpired lease on, ascending
     */
    public List<Integer> owned(String relayId) {
        long now = db.clock().millis();
        List<Integer> out = new ArrayList<>();
        for (Lease l : leases().values()) {
            if (relayId.equals(l.owner()) && l.leaseUntilMs() > now) {
                out.add(l.partition());
            }
        }
        return out;
    }

    /** @return partition to lease, for every partition that ever had one */
    public Map<Integer, Lease> leases() {
        Map<Integer, Lease> out = new LinkedHashMap<>();
        db.rows(LEASES, "", "\uffff").forEach((k, v) -> out.put(Integer.parseInt(k), (Lease) v));
        return out;
    }

    /** @return ownership changes (takes and releases) so far */
    public synchronized long ownerChanges() {
        return ownerChanges;
    }
}
