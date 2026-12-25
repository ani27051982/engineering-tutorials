package com.tutorials.controlplane.settings;

import java.nio.ByteBuffer;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.Set;
import java.util.TreeSet;

/**
 * Keys that must stop working at once, even while the admin system is down. A second, much
 * smaller file with its own signing key and its own writer. Like the settings it always has the
 * same size: 1,000 slots of 32 bytes.
 *
 * @param version   grows with every change
 * @param writtenAt when it was written
 * @param hashes    SHA-256 of the stopped keys
 * @param bytes     the file. Do not change the array
 * @author Animesh Kumar Dubey
 */
public record StopList(long version, long writtenAt, Set<String> hashes, byte[] bytes) {

    /** How many keys fit. */
    public static final int SLOTS = 1_000;
    /** Size of every stop list, in bytes. */
    public static final int FILE_SIZE = Envelope.HEADER + SLOTS * 32 + Envelope.TRAILER;

    private static final String WHAT = "STOPLIST";
    private static final String GROUP = "every";

    /**
     * Writes a stop list.
     *
     * @param version   its number
     * @param writtenAt the time now
     * @param hashes    the stopped keys
     * @param key       signs it
     * @return the file
     * @throws IllegalArgumentException if there are more than {@link #SLOTS}
     */
    public static StopList write(long version, long writtenAt, Set<String> hashes, SigningKey key) {
        if (hashes.size() > SLOTS) {
            throw new IllegalArgumentException("the stop list has room for " + SLOTS + " keys");
        }
        ByteBuffer file = Envelope.begin(WHAT, FILE_SIZE, version, writtenAt, 0, GROUP, key, hashes.size());
        for (String hash : new TreeSet<>(hashes)) {
            file.put(HexFormat.of().parseHex(hash));
        }
        return new StopList(version, writtenAt, Set.copyOf(hashes), Envelope.seal(file, key));
    }

    /**
     * Reads and checks a stop list.
     *
     * @param bytes   the file
     * @param trusted the keys to believe
     * @param current what the server has now, or null
     * @return the stop list
     * @throws Refused if any check fails
     */
    public static StopList check(byte[] bytes, TrustedKeys trusted, StopList current) throws Refused {
        Envelope.check(bytes, WHAT, FILE_SIZE, trusted, GROUP, EnumSet.allOf(Check.class));
        Envelope.Header h = Envelope.header(bytes);
        if (current != null && h.version() < current.version()) {
            throw new Refused(Check.VERSION, "version " + h.version() + " is older than " + current.version());
        }
        Set<String> hashes = new TreeSet<>();
        ByteBuffer file = ByteBuffer.wrap(bytes).position(Envelope.HEADER);
        byte[] hash = new byte[32];
        for (int i = 0; i < Math.clamp(h.used()[0], 0, SLOTS); i++) {
            file.get(hash);
            hashes.add(HexFormat.of().formatHex(hash));
        }
        return new StopList(h.version(), h.writtenAt(), Set.copyOf(hashes), bytes);
    }
}
