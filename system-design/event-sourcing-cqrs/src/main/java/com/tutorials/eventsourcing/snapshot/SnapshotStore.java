package com.tutorials.eventsourcing.snapshot;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Keeps the latest snapshot per account, in memory.
 *
 * <p>Only the newest snapshot matters. An older snapshot never replaces a newer
 * one: two commands on the same account can finish out of order, and keeping the
 * older state would force longer replays (never wrong answers, because events
 * after the snapshot version are always replayed).
 *
 * @author Animesh Kumar Dubey
 */
public final class SnapshotStore {

    private final Map<String, Snapshot> latest = new ConcurrentHashMap<>();
    private int saves;

    /**
     * Saves {@code snapshot} unless a newer one is already stored.
     *
     * @param snapshot the snapshot to keep
     */
    public synchronized void save(Snapshot snapshot) {
        latest.merge(snapshot.accountId(), snapshot,
                (old, candidate) -> candidate.version() > old.version() ? candidate : old);
        saves++;
    }

    /**
     * @param accountId the account
     * @return its newest snapshot, if any
     */
    public Optional<Snapshot> latest(String accountId) {
        return Optional.ofNullable(latest.get(accountId));
    }

    /** @return how many snapshots have been saved in total (for tests and metrics) */
    public synchronized int saves() {
        return saves;
    }
}
