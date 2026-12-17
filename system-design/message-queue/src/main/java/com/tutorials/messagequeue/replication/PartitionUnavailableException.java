package com.tutorials.messagequeue.replication;

/**
 * The partition has no leader: every in-sync replica is down and unclean leader
 * election is off. Reads and writes wait for an in-sync replica to come back (HTTP 503).
 *
 * @author Animesh Kumar Dubey
 */
public final class PartitionUnavailableException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * @param partition the offline partition, for the message
     */
    public PartitionUnavailableException(String partition) {
        super("partition " + partition + " is offline: no in-sync replica is alive");
    }
}
