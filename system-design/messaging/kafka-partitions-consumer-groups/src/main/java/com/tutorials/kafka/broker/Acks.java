package com.tutorials.kafka.broker;

/**
 * The producer's {@code acks} setting: when the leader answers a produce request.
 *
 * @author Animesh Kumar Dubey
 */
public enum Acks {
    /** Fire and forget: the producer does not wait at all; a lost request is never noticed. */
    ZERO,
    /** After the leader appended to its own log; lost if the leader dies before a follower copies it. */
    ONE,
    /** After every in-sync replica has it (the high watermark passed it), and only if the ISR
     *  has at least min.insync.replicas members. */
    ALL;

    /**
     * @param s {@code 0}, {@code 1} or {@code all} (also {@code -1})
     * @return the setting
     */
    public static Acks parse(String s) {
        return switch (s.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "0" -> ZERO;
            case "1" -> ONE;
            case "all", "-1" -> ALL;
            default -> throw new IllegalArgumentException("acks must be 0, 1 or all");
        };
    }

    /** @return {@code 0}, {@code 1} or {@code all} */
    public String label() {
        return switch (this) {
            case ZERO -> "0";
            case ONE -> "1";
            case ALL -> "all";
        };
    }
}
