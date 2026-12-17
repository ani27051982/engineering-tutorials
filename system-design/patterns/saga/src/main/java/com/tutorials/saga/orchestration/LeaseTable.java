package com.tutorials.saga.orchestration;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The coordination service (ZooKeeper, etcd, or a database table with a lease column):
 * member heartbeats and one lease per partition.
 *
 * <p>Leases are held by a <b>session</b> ({@code orch-2/3}: instance orch-2, third start),
 * not by an instance name, so an instance that restarts does not inherit the leases (and
 * tokens) of its previous life; it waits for them to expire like anyone else.
 *
 * <p>A lease has an owner, an expiry and a <b>fencing token</b>. The token of a partition
 * grows by one every time the lease changes hands (or is taken again after expiring), and
 * never goes back. Renewing keeps the token. The saga log refuses writes with an older
 * token, so at most one owner's writes count, even when two instances believe they own the
 * same partition for a moment.
 *
 * @author Animesh Kumar Dubey
 */
public final class LeaseTable {

    /**
     * A partition lease.
     *
     * @param partition partition
     * @param owner     session id ({@code <instance>/<start number>})
     * @param token     fencing token
     * @param expiresAt expiry, microseconds
     */
    public record Lease(int partition, String owner, long token, long expiresAt) {
    }

    private final Lease[] leases;
    private final long[] tokens;
    private final Map<String, Long> members = new TreeMap<>();
    private final Map<String, String> sessions = new TreeMap<>();
    private long acquisitions;

    /**
     * @param partitions number of partitions
     */
    public LeaseTable(int partitions) {
        this.leases = new Lease[partitions];
        this.tokens = new long[partitions];
    }

    /**
     * Takes or renews a partition lease.
     *
     * @param p   partition
     * @param who instance id
     * @param now time
     * @param ttl time to live
     * @return the lease, or null if another instance holds a live one
     */
    public Lease tryAcquire(int p, String who, long now, long ttl) {
        Lease cur = leases[p];
        if (cur != null && cur.expiresAt() > now) {
            if (!cur.owner().equals(who)) {
                return null;
            }
            leases[p] = new Lease(p, who, cur.token(), now + ttl);
            return leases[p];
        }
        acquisitions++;
        leases[p] = new Lease(p, who, ++tokens[p], now + ttl);
        return leases[p];
    }

    /**
     * Renews a lease the caller holds.
     *
     * @param p     partition
     * @param who   instance id
     * @param token the token it holds
     * @param now   time
     * @param ttl   time to live
     * @return the renewed lease, or null if it expired or changed hands
     */
    public Lease renew(int p, String who, long token, long now, long ttl) {
        Lease cur = leases[p];
        if (cur == null || !cur.owner().equals(who) || cur.token() != token || cur.expiresAt() <= now) {
            return null;
        }
        leases[p] = new Lease(p, who, token, now + ttl);
        return leases[p];
    }

    /**
     * Gives a lease up early (graceful hand-off when the instance should no longer own it).
     *
     * @param p     partition
     * @param who   instance id
     * @param token the token it holds
     */
    public void release(int p, String who, long token) {
        Lease cur = leases[p];
        if (cur != null && cur.owner().equals(who) && cur.token() == token) {
            leases[p] = null;
        }
    }

    /**
     * @param p   partition
     * @param now time
     * @return the live lease, or null when nobody holds one
     */
    public Lease current(int p, long now) {
        Lease cur = leases[p];
        return cur != null && cur.expiresAt() > now ? cur : null;
    }

    /**
     * Records that an instance is alive.
     *
     * @param member  instance id
     * @param session the instance's session (a new one after every restart)
     * @param now     time
     * @param ttl     how long the heartbeat counts
     */
    public void heartbeat(String member, String session, long now, long ttl) {
        members.put(member, now + ttl);
        sessions.put(member, session);
    }

    /**
     * @param now time
     * @return instances whose heartbeat has not expired, sorted
     */
    public List<String> liveMembers(long now) {
        List<String> out = new ArrayList<>();
        members.forEach((m, until) -> {
            if (until > now) {
                out.add(m);
            }
        });
        return out;
    }

    /** @return number of partitions */
    public int partitions() {
        return leases.length;
    }

    /** @return leases granted to a new holder (not renewals) */
    public long acquisitions() {
        return acquisitions;
    }
}
