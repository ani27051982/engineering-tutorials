package com.tutorials.writepolicies.sim;

/**
 * One simulation run's numbers (latencies in milliseconds).
 *
 * @param policy            policy id
 * @param workload          workload name
 * @param reads             reads completed
 * @param writes            writes completed
 * @param readP50           read latency median
 * @param readP95           read latency 95th percentile
 * @param readP99           read latency 99th percentile
 * @param writeP50          write latency median
 * @param writeP95          write latency 95th percentile
 * @param writeP99          write latency 99th percentile
 * @param hitRatio          reads served by the cache / successful reads
 * @param dbReadsPerSec     database reads per second (loads, fallbacks, refreshes)
 * @param dbWritesPerSec    database write calls per second (a batch counts once)
 * @param dbRowsPerSec      database rows written per second
 * @param writesAcked       writes acknowledged to clients
 * @param staleReads        reads that returned a version older than an acknowledged write
 * @param lostWrites        acknowledged writes the database never got
 * @param errors            failed requests (database errors)
 * @param rejected          writes refused by back-pressure
 * @param waits             times a reader waited for another reader's load or lease
 * @param staleSetsRejected cache fills refused because something newer was there
 * @author Animesh Kumar Dubey
 */
public record SimResult(String policy, String workload, long reads, long writes, double readP50, double readP95,
                        double readP99, double writeP50, double writeP95, double writeP99, double hitRatio,
                        double dbReadsPerSec, double dbWritesPerSec, double dbRowsPerSec, long writesAcked,
                        long staleReads, long lostWrites, long errors, long rejected, long waits,
                        long staleSetsRejected) {
}
