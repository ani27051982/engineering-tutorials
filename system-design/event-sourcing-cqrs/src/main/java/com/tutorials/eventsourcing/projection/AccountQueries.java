package com.tutorials.eventsourcing.projection;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * The query side as the HTTP layer sees it: read-model lookups plus the position the
 * read model has reached, which is what read-your-writes needs.
 *
 * @author Animesh Kumar Dubey
 */
public interface AccountQueries {

    /**
     * @param accountId the account
     * @return its summary, if the read model has seen it opened
     */
    Optional<AccountSummary> find(String accountId);

    /** @return every summary, sorted by account id */
    List<AccountSummary> all();

    /** @return the global position of the last event applied to the read model */
    long lastPosition();

    /**
     * Read-your-writes: blocks until the read model has applied {@code position} (the
     * position a command returned) or the timeout passes.
     *
     * @param position the global position to wait for
     * @param timeout  how long to wait at most
     * @return true if the read model reached the position
     * @throws InterruptedException if the waiting thread is interrupted
     */
    boolean awaitPosition(long position, Duration timeout) throws InterruptedException;
}
