package com.tutorials.kafka.broker;

/**
 * The leader's answer to one batch.
 *
 * @param error       {@link Errors#NONE} or why it was refused
 * @param baseOffset  offset of the first record (also for a duplicate), or -1
 * @param lastOffset  offset of the last record, or -1
 * @param leaderEpoch epoch of the leader that appended it, or -1
 * @author Animesh Kumar Dubey
 */
public record ProduceResult(Errors error, long baseOffset, long lastOffset, int leaderEpoch) {

    /**
     * @param error the error
     * @return a refusal
     */
    public static ProduceResult failed(Errors error) {
        return new ProduceResult(error, -1, -1, -1);
    }

    /** @return true if the records are in the log (newly or from an earlier attempt) */
    public boolean written() {
        return error == Errors.NONE || error == Errors.DUPLICATE_SEQUENCE;
    }
}
