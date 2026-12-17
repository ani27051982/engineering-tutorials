package com.mr;

/**
 * Base (Java 8) version of the class in the multi-release JAR sample. It lives at the root of
 * the JAR and is used by Java 8, or by any runtime when no newer versioned copy applies.
 *
 * @author Animesh Kumar Dubey
 */
public final class Version {

    private Version() {
    }

    /**
     * Says which copy of the class was loaded.
     *
     * @return "base (Java 8) implementation"
     */
    public static String describe() {
        return "base (Java 8) implementation";
    }
}
