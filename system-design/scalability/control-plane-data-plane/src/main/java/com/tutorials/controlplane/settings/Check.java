package com.tutorials.controlplane.settings;

/**
 * What a server checks before it believes a file, in this order: first what is cheap and says
 * the most, last what needs the content.
 *
 * @author Animesh Kumar Dubey
 */
public enum Check {
    /** The length, the first eight bytes and the format number. Finds files that are cut short. */
    FORMAT,
    /** SHA-256 over everything before it. Finds damage. */
    CHECKSUM,
    /** Ed25519 with a key that this server trusts. Finds files that somebody else wrote. */
    SIGNATURE,
    /** The file is meant for this group of servers. */
    GROUP,
    /** Not older than what is served, and not the same number with other content. */
    VERSION,
    /** Names, limits and numbers make sense, and the unused slots are empty. */
    SCHEMA,
    /** Every route leads to a backend and asks for a switch that exist. */
    REFERENCES,
    /** Not suddenly half empty, unless an operator said so. */
    SHRUNK
}
