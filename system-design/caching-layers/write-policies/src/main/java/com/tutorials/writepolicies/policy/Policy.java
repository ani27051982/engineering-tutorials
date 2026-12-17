package com.tutorials.writepolicies.policy;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Every combination of read path, write path and write-back durability in the lesson.
 * The ones marked "bug" exist to show an anomaly in a test; they are not offered by the
 * HTTP service.
 *
 * @author Animesh Kumar Dubey
 */
public enum Policy {

    /** App reads the cache, loads from the DB on a miss and sets; writes DB then delete. */
    CACHE_ASIDE("cache-aside", ReadPath.ASIDE, WritePath.DELETE_AFTER_WRITE, Durability.NONE, true),
    /** Bug: cache-aside that sets the new value after the DB write (writer-writer race). */
    CACHE_ASIDE_SET("cache-aside-set", ReadPath.ASIDE, WritePath.SET_AFTER_WRITE, Durability.NONE, false),
    /** Cache-aside with version compare-and-set on fills and tombstones on writes. */
    CACHE_ASIDE_VERSIONED("cache-aside-versioned", ReadPath.ASIDE_VERSIONED, WritePath.INVALIDATE, Durability.NONE,
            true),
    /** Cache-aside with memcache-style leases: stale sets refused, one loader per hot miss. */
    CACHE_ASIDE_LEASES("cache-aside-leases", ReadPath.ASIDE_LEASES, WritePath.DELETE_AFTER_WRITE, Durability.NONE,
            true),
    /** The cache loads on a miss (single-flight); writes go around it and invalidate. */
    READ_THROUGH("read-through", ReadPath.THROUGH, WritePath.INVALIDATE, Durability.NONE, true),
    /** Bug: write-around that does not invalidate and relies on the TTL. */
    WRITE_AROUND_TTL_ONLY("write-around-ttl-only", ReadPath.THROUGH, WritePath.NONE, Durability.NONE, false),
    /** Writes update the DB, then the cache; reads are read-through. */
    WRITE_THROUGH("write-through", ReadPath.THROUGH, WritePath.UPDATE_AFTER_WRITE, Durability.NONE, true),
    /** Bug: write-through that updates the cache before the DB. */
    WRITE_THROUGH_CACHE_FIRST("write-through-cache-first", ReadPath.THROUGH, WritePath.CACHE_FIRST,
            Durability.NONE, false),
    /** Writes go to the cache and are flushed to the DB later, in batches. */
    WRITE_BACK("write-back", ReadPath.WRITE_BACK, WritePath.BACK, Durability.NONE, true),
    /** Write-back whose node appends each write to a write-ahead log before acking. */
    WRITE_BACK_WAL("write-back-wal", ReadPath.WRITE_BACK, WritePath.BACK, Durability.WAL, true),
    /** Write-back that copies each dirty record to a replica node before acking. */
    WRITE_BACK_REPLICATED("write-back-replicated", ReadPath.WRITE_BACK, WritePath.BACK, Durability.REPLICATED, true),
    /** Read-through that reloads hot entries before they expire; writes are write-through. */
    REFRESH_AHEAD("refresh-ahead", ReadPath.THROUGH_REFRESH_AHEAD, WritePath.UPDATE_AFTER_WRITE, Durability.NONE,
            true);

    /** How a read finds its value. */
    public enum ReadPath { ASIDE, ASIDE_VERSIONED, ASIDE_LEASES, THROUGH, THROUGH_REFRESH_AHEAD, WRITE_BACK }

    /** How a write reaches the database and the cache. */
    public enum WritePath {
        SET_AFTER_WRITE, DELETE_AFTER_WRITE, INVALIDATE, NONE, UPDATE_AFTER_WRITE, CACHE_FIRST, BACK
    }

    /** What protects write-back data that is only in memory. */
    public enum Durability { NONE, WAL, REPLICATED }

    private final String id;
    private final ReadPath read;
    private final WritePath write;
    private final Durability durability;
    private final boolean served;

    Policy(String id, ReadPath read, WritePath write, Durability durability, boolean served) {
        this.id = id;
        this.read = read;
        this.write = write;
        this.durability = durability;
        this.served = served;
    }

    /** @return the name used in URLs and tables, for example {@code write-back-wal} */
    public String id() {
        return id;
    }

    /** @return the read path */
    public ReadPath read() {
        return read;
    }

    /** @return the write path */
    public WritePath write() {
        return write;
    }

    /** @return the write-back durability */
    public Durability durability() {
        return durability;
    }

    /** @return true for write-back policies */
    public boolean writeBack() {
        return write == WritePath.BACK;
    }

    /** @return the policies the HTTP service offers (no bug variants) */
    public static List<Policy> served() {
        List<Policy> out = new ArrayList<>();
        for (Policy p : values()) {
            if (p.served) {
                out.add(p);
            }
        }
        return out;
    }

    /**
     * Parses a policy id; {@code write-around} is accepted for {@code read-through}, whose
     * writes are write-around.
     *
     * @param id for example {@code write-through}
     * @return the policy
     * @throws IllegalArgumentException for an unknown id
     */
    public static Policy parse(String id) {
        String s = id.trim().toLowerCase(Locale.ROOT);
        if (s.equals("write-around") || s.equals("write-behind")) {
            return s.equals("write-around") ? READ_THROUGH : WRITE_BACK;
        }
        for (Policy p : values()) {
            if (p.id.equals(s)) {
                return p;
            }
        }
        throw new IllegalArgumentException("unknown policy " + id);
    }
}
