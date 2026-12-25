package com.tutorials.controlplane.settings;

/**
 * A file was refused as a whole.
 *
 * @author Animesh Kumar Dubey
 */
public final class Refused extends Exception {

    private static final long serialVersionUID = 1L;

    private final Check check;

    /**
     * Creates the refusal.
     *
     * @param check which check it failed
     * @param why   what is wrong, for people
     */
    public Refused(Check check, String why) {
        super(why);
        this.check = check;
    }

    /** @return the check that the file failed */
    public Check check() {
        return check;
    }
}
