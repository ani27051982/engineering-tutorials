package com.tutorials.outbox.relay;

import com.tutorials.outbox.broker.Message;

/**
 * Told about every message a relay got acknowledged (the HTTP service records publish lag
 * in a histogram; the simulation collects lags for its percentiles).
 *
 * @author Animesh Kumar Dubey
 */
@FunctionalInterface
public interface PublishObserver {

    /** Ignores everything. */
    PublishObserver NONE = m -> { };

    /**
     * One acknowledged publish.
     *
     * @param stored the message as the broker stored it (publish time, partition, offset)
     */
    void published(Message stored);
}
