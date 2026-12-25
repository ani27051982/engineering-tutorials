package com.tutorials.controlplane.control;

import com.tutorials.controlplane.settings.Group;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The small object that says which settings file is the current one. It is replaced in one step,
 * and only by a publisher that has seen the one before. That is what makes a publish happen as a
 * whole or not at all. Always 160 bytes.
 *
 * @param object  name of the settings file
 * @param term    lease term of the publisher that wrote it
 * @param cycle   grows with every publish
 * @param version version of the settings in the file
 * @author Animesh Kumar Dubey
 */
public record Pointer(String object, long term, long cycle, long version) {

    private static final int SIZE = 160;
    private static final Pattern TEXT = Pattern.compile(
            "(settings-[a-z0-9-]{1,60}) (\\d{1,18}) (\\d{1,18}) (\\d{1,18}) *");

    /**
     * Name of the pointer of a group.
     *
     * @param group the group of servers
     * @return the object name
     */
    public static String name(Group group) {
        return "pointer-" + group.label();
    }

    /** @return the pointer as it is stored */
    public byte[] bytes() {
        return String.format("%-" + SIZE + "s", object + " " + term + " " + cycle + " " + version)
                .getBytes(StandardCharsets.US_ASCII);
    }

    /**
     * Reads a pointer. Nobody signs it, so nothing in it is trusted: it only says where to look, and the file
     * it leads to must stand on its own.
     *
     * @param bytes the object
     * @return the pointer, empty if it is damaged
     */
    public static Optional<Pointer> parse(byte[] bytes) {
        Matcher m = TEXT.matcher(new String(bytes, StandardCharsets.US_ASCII));
        return m.matches() ? Optional.of(new Pointer(m.group(1), Long.parseLong(m.group(2)),
                Long.parseLong(m.group(3)), Long.parseLong(m.group(4)))) : Optional.empty();
    }
}
