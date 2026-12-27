package com.tutorials.controlplane.settings;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Decides whether a server believes a settings file. All checks of {@link Check}, in that order;
 * the first one that fails refuses the whole file. There is no "use the good half".
 *
 * @author Animesh Kumar Dubey
 */
public final class FileChecks {

    private final Layout layout;
    private final TrustedKeys trusted;
    private final Group group;
    private final Set<Check> checks;

    private FileChecks(Layout layout, TrustedKeys trusted, Group group, Set<Check> checks) {
        this.layout = layout;
        this.trusted = trusted;
        this.group = group;
        this.checks = checks;
    }

    /**
     * Creates the checks of one server.
     *
     * @param layout  the layout that it expects
     * @param trusted the keys that it believes
     * @param group   its group
     */
    public FileChecks(Layout layout, TrustedKeys trusted, Group group) {
        this(layout, trusted, group, EnumSet.allOf(Check.class));
    }

    /**
     * The same without some checks. Only for the examples, which show what each check is good for.
     *
     * @param missing the checks to leave out
     * @return new checks
     */
    public FileChecks without(Set<Check> missing) {
        Set<Check> left = EnumSet.copyOf(checks);
        left.removeAll(missing);
        return new FileChecks(layout, trusted, group, left);
    }

    /**
     * The same checks for the servers of another group.
     *
     * @param other the group
     * @return new checks
     */
    public FileChecks forGroup(Group other) {
        return new FileChecks(layout, trusted, other, checks);
    }

    /** @return the layout that this server expects */
    public Layout layout() {
        return layout;
    }

    /** @return the group of this server */
    public Group group() {
        return group;
    }

    /**
     * Reads and checks a file.
     *
     * @param bytes   what came from the store, the disk or the release image
     * @param current what the server has now, or null
     * @return the file
     * @throws Refused if any check fails
     */
    public SettingsFile check(byte[] bytes, SettingsFile current) throws Refused {
        // With the first check in place this is the same array. Without it, the reader needs the full length.
        byte[] full = bytes.length == layout.fileSize() || checks.contains(Check.FORMAT) ? bytes
                : Arrays.copyOf(bytes, layout.fileSize());
        Envelope.check(full, SettingsFile.WHAT, layout.fileSize(), trusted, group.label(), checks);
        SettingsFile file = SettingsFile.read(full, layout);
        if (checks.contains(Check.VERSION) && current != null) {
            if (file.version() < current.version()) {
                throw new Refused(Check.VERSION, "version " + file.version() + " is older than " + current.version());
            }
            if (file.version() == current.version() && !file.settings().equals(current.settings())) {
                throw new Refused(Check.VERSION, "version " + file.version() + " with other content than before");
            }
        }
        if (checks.contains(Check.SCHEMA)) {
            refuse(Check.SCHEMA, Rules.schema(file.settings(), layout));
            if (!file.readsBack(layout)) {
                throw new Refused(Check.SCHEMA, "the slots hold something that does not belong there");
            }
        }
        if (checks.contains(Check.REFERENCES)) {
            refuse(Check.REFERENCES, Rules.references(file.settings()));
        }
        // The confirmed deletion may be several versions back, if this server has slept through them.
        if (checks.contains(Check.SHRUNK) && current != null && file.bigDeletionAt() <= current.version()) {
            String shrunk = Rules.shrunk(current.settings(), file.settings());
            refuse(Check.SHRUNK, shrunk == null ? List.of() : List.of(shrunk));
        }
        return file;
    }

    private static void refuse(Check check, List<String> problems) throws Refused {
        if (!problems.isEmpty()) {
            throw new Refused(check, problems.get(0)
                    + (problems.size() > 1 ? ", and " + (problems.size() - 1) + " more" : ""));
        }
    }
}
