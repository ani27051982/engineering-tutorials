package com.tutorials.controlplane.settings;

/**
 * The two groups of servers. New settings go to the first one before they go to all others.
 *
 * @author Animesh Kumar Dubey
 */
public enum Group {
    /** The few servers that get new settings first. */
    FIRST("first"),
    /** All other servers. */
    REST("rest");

    private final String label;

    Group(String label) {
        this.label = label;
    }

    /** @return the name in files, objects and metrics */
    public String label() {
        return label;
    }
}
