package com.tutorials.controlplane.settings;

/**
 * How many slots of each kind a settings file has. Both planes must agree on it. The size of the
 * file follows from the layout alone and never from what is in the slots.
 *
 * @param backends  slots for backends
 * @param routes    slots for routes
 * @param customers slots for customers
 * @param switches  slots for feature switches
 * @author Animesh Kumar Dubey
 */
public record Layout(int backends, int routes, int customers, int switches) {

    static final int BACKEND = 128;
    static final int ROUTE = 128;
    static final int CUSTOMER = 128;
    static final int SWITCH = 64;

    /** @return the layout of the running service: room for 10,000 customers */
    public static Layout standard() {
        return new Layout(64, 128, 10_000, 64);
    }

    /** @return a small layout for examples and tests that read thousands of files */
    public static Layout small() {
        return new Layout(8, 16, 200, 8);
    }

    /** @return slots of all kinds */
    public int slots() {
        return backends + routes + customers + switches;
    }

    /** @return size of every file with this layout, in bytes */
    public int fileSize() {
        return Envelope.HEADER + backends * BACKEND + routes * ROUTE + customers * CUSTOMER + switches * SWITCH
                + Envelope.TRAILER;
    }
}
