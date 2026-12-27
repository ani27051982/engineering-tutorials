package com.tutorials.kafka.sim;

import java.util.List;

/**
 * What one {@link World} run measured. Latencies in milliseconds.
 *
 * @param config               row label
 * @param produced             records the application handed to producers
 * @param acked                records acknowledged to the application
 * @param failed               records that failed for good
 * @param produceP50           produce latency (send to ack), median
 * @param produceP95           95th percentile
 * @param produceP99           99th percentile
 * @param e2eP50               end to end (send to processed), median
 * @param e2eP95               95th percentile
 * @param e2eP99               99th percentile
 * @param consumed             distinct records processed
 * @param duplicatesProcessed  records processed more than once (at-least-once redelivery)
 * @param outOfOrder           records processed after a later record of the same key
 * @param outOfOrderAcrossSalts the same, counted per original key (a salted hot key is
 *                             spread over several partitions, so its order is not kept)
 * @param lost                 acknowledged records that are not in the log (data loss)
 * @param backlog              acknowledged records still waiting for a consumer at the end
 * @param logDuplicates        records written to the log twice (producer retries)
 * @param requests             produce requests sent
 * @param avgBatchRecords      records per batch
 * @param compressionRatio     bytes on the wire / uncompressed bytes
 * @param wireMBps             produce bytes on the wire per second
 * @param brokerUtilization    share of their time that the brokers spent serving requests (0 to 1),
 *                             while records arrive and counting only brokers that are up
 * @param maxLag               largest total consumer lag seen (records)
 * @param maxPartitionLag      largest lag of a single partition
 * @param finalLag             total lag at the end of the run
 * @param hottestPartitionShare share of records on the busiest partition
 * @param retries              batch retries
 * @param leaderElections      leader elections
 * @param isrShrinks           ISR removals
 * @param rebalanceRounds      completed rebalance rounds
 * @param partitionsMoved      partitions that changed owner (the first assignment is not a change)
 * @param pausedPartitionSec   total partition-seconds with no active consumer (after the first assignment)
 * @param maxPartitionPauseMs  longest single pause of one partition
 * @param lagSeries            once a second: seconds, total lag, largest partition lag
 * @author Animesh Kumar Dubey
 */
public record Result(String config, long produced, long acked, long failed, double produceP50, double produceP95,
                     double produceP99, double e2eP50, double e2eP95, double e2eP99, long consumed,
                     long duplicatesProcessed, long outOfOrder, long outOfOrderAcrossSalts, long lost, long backlog, long logDuplicates, long requests,
                     double avgBatchRecords, double compressionRatio, double wireMBps, double brokerUtilization,
                     long maxLag, long maxPartitionLag, long finalLag, double hottestPartitionShare, long retries,
                     long leaderElections, long isrShrinks, long rebalanceRounds, long partitionsMoved,
                     double pausedPartitionSec, double maxPartitionPauseMs, List<long[]> lagSeries) {
}
