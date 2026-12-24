package com.tutorials.changelog.sim;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The numbers of one simulation run.
 *
 * @param strategy         who deletes
 * @param invalidatorStops true when the invalidator was down for 2 s
 * @param reads            reads answered
 * @param writes           writes committed
 * @param appCrashes       app servers that died between commit and first delete
 * @param hitPercent       reads answered by the cache
 * @param staleReads       reads that returned a value older than a commit before the read began
 * @param longestStaleMs   largest age of such a value
 * @param packets          delete packets on the network, from app servers and invalidator
 * @param deletes          deletes inside them
 * @param usefulPercent    deletes that really removed an entry
 * @param refusedFills     fills that a node refused as too old
 * @param dbReadsPerSecond database reads per second
 * @param staleKeysAtEnd   cached keys that differ from the database after everything has settled
 * @param staleBySecond    stale reads in each second of the run
 * @author Animesh Kumar Dubey
 */
public record SimResult(Strategy strategy, boolean invalidatorStops, long reads, long writes, long appCrashes,
                        double hitPercent, long staleReads, double longestStaleMs, long packets, long deletes,
                        double usefulPercent, long refusedFills, long dbReadsPerSecond, int staleKeysAtEnd,
                        List<Long> staleBySecond) {

    /** @return the row for the golden file */
    Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("strategy", strategy.label());
        m.put("reads", reads);
        m.put("writes", writes);
        m.put("appCrashes", appCrashes);
        m.put("hitPercent", hitPercent);
        m.put("staleReads", staleReads);
        m.put("longestStaleMs", longestStaleMs);
        m.put("packets", packets);
        m.put("deletes", deletes);
        m.put("usefulPercent", usefulPercent);
        m.put("refusedFills", refusedFills);
        m.put("dbReadsPerSecond", dbReadsPerSecond);
        m.put("staleKeysAtEnd", staleKeysAtEnd);
        m.put("staleBySecond", staleBySecond);
        return m;
    }
}
