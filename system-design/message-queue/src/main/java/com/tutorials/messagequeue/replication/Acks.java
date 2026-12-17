package com.tutorials.messagequeue.replication;

import java.util.Locale;

/**
 * The producer's {@code acks} setting: how many replicas must have a record before the
 * producer hears "success".
 *
 * <ul>
 *   <li>{@link #NONE} ({@code acks=0}): fire and forget; the producer never learns of a failure.</li>
 *   <li>{@link #LEADER} ({@code acks=1}): the leader appended it. Lost if the leader dies
 *       before a follower copied it.</li>
 *   <li>{@link #ALL} ({@code acks=all} or {@code -1}): every replica in the in-sync replica set
 *       has it (the high watermark passed it), and the ISR had at least
 *       {@code min.insync.replicas} members when it was written.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public enum Acks {
    /** {@code acks=0}. */
    NONE,
    /** {@code acks=1}. */
    LEADER,
    /** {@code acks=all}. */
    ALL;

    /**
     * Parses Kafka's spelling.
     *
     * @param s {@code 0}, {@code 1}, {@code all} or {@code -1}
     * @return the setting
     */
    public static Acks parse(String s) {
        return switch (s == null ? "" : s.toLowerCase(Locale.ROOT)) {
            case "0" -> NONE;
            case "1" -> LEADER;
            case "all", "-1" -> ALL;
            default -> throw new IllegalArgumentException("acks must be 0, 1 or all");
        };
    }

    /** @return Kafka's spelling: {@code 0}, {@code 1} or {@code all} */
    public String label() {
        return switch (this) {
            case NONE -> "0";
            case LEADER -> "1";
            case ALL -> "all";
        };
    }
}
