package com.tutorials.saga.orchestration;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The durable saga log: one row per saga id, written before every command is sent
 * (write-ahead), so an orchestrator that crashes loses nothing but time. Whoever owns the
 * partition next reads the open rows and resends each saga's current command; participants
 * deduplicate it.
 *
 * <p><b>Fencing.</b> The log remembers the highest fencing token it has seen per partition
 * and refuses a write with a lower one. Lease tokens only grow, so once a new owner has
 * written with token 8, the old owner (paused for longer than its lease, then waking up
 * with token 7) cannot overwrite anything, and since it writes before it sends, it sends
 * nothing either. The storage enforces this, not the orchestrator: an orchestrator that
 * does not know it has lost its lease is exactly the one that cannot be trusted to check.
 *
 * <p>In production this is a table keyed by saga id (or a compacted log) in a replicated
 * database; the token check is a conditional write ({@code ... WHERE token <= :token}).
 *
 * @author Animesh Kumar Dubey
 */
public final class SagaLog {

    private final Map<String, SagaRecord> rows = new LinkedHashMap<>();
    private final Map<Integer, Set<String>> open = new HashMap<>();
    private final long[] highestToken;
    private final boolean fencing;
    private long writes;
    private long fencedWrites;

    /**
     * @param partitions number of partitions
     * @param fencing    refuse writes with an older token (off only to show the bug)
     */
    public SagaLog(int partitions, boolean fencing) {
        this.highestToken = new long[partitions];
        this.fencing = fencing;
    }

    /**
     * Inserts a new saga (by the API, before any owner touches it). Idempotent by saga id.
     *
     * @param r the row
     * @return false if the saga already existed
     */
    public boolean insert(SagaRecord r) {
        if (rows.containsKey(r.sagaId)) {
            return false;
        }
        rows.put(r.sagaId, r.copy());
        open.computeIfAbsent(r.partition, p -> new LinkedHashSet<>()).add(r.sagaId);
        writes++;
        return true;
    }

    /**
     * Writes a row, fenced by the writer's lease token.
     *
     * @param r     the new row
     * @param token the writer's fencing token for the row's partition
     * @throws FencedException if a newer token has written to this partition
     */
    public void write(SagaRecord r, long token) {
        int p = r.partition;
        if (fencing && token < highestToken[p]) {
            fencedWrites++;
            throw new FencedException("write of " + r.sagaId + " " + r.state + " with token " + token
                    + " refused: partition " + p + " is at token " + highestToken[p]);
        }
        highestToken[p] = Math.max(highestToken[p], token);
        r.token = token;
        r.version++;
        rows.put(r.sagaId, r.copy());
        Set<String> set = open.computeIfAbsent(p, x -> new LinkedHashSet<>());
        if (r.state.terminal()) {
            set.remove(r.sagaId);
        } else {
            set.add(r.sagaId);
        }
        writes++;
    }

    /**
     * @param sagaId saga
     * @return a copy of its row, or null
     */
    public SagaRecord get(String sagaId) {
        SagaRecord r = rows.get(sagaId);
        return r == null ? null : r.copy();
    }

    /**
     * @param partition partition
     * @return copies of its sagas that have not ended, oldest first
     */
    public List<SagaRecord> open(int partition) {
        List<SagaRecord> out = new ArrayList<>();
        for (String id : open.getOrDefault(partition, Set.of())) {
            out.add(rows.get(id).copy());
        }
        return out;
    }

    /**
     * Models a log that was never durable: the open sagas of these partitions lived only
     * in a crashed process and are gone (used only to show that bug).
     *
     * @param partitions the crashed owner's partitions
     */
    public void forget(Collection<Integer> partitions) {
        for (int p : partitions) {
            for (String id : open.getOrDefault(p, Set.of())) {
                rows.remove(id);
            }
            open.remove(p);
        }
    }

    /** @return every row (live view, do not modify) */
    public Collection<SagaRecord> all() {
        return rows.values();
    }

    /** @return open sagas over all partitions */
    public int openCount() {
        return open.values().stream().mapToInt(Set::size).sum();
    }

    /**
     * @param partition partition
     * @return highest fencing token written
     */
    public long highestToken(int partition) {
        return highestToken[partition];
    }

    /** @return successful writes */
    public long writes() {
        return writes;
    }

    /** @return writes refused by fencing */
    public long fencedWrites() {
        return fencedWrites;
    }
}
