/*
 * Second source file of the JEP 458 sample: compiled automatically because Main refers to it.
 * Author: Animesh Kumar Dubey
 */

/**
 * Builds greetings with a configurable salutation.
 *
 * <p>Lives in its own file on purpose: the Java 22 source launcher compiles it on demand when
 * Main.java refers to it.
 *
 * @author Animesh Kumar Dubey
 */
class Greeter {

    private final String salutation;

    /** @param salutation word placed before the name */
    Greeter(String salutation) {
        this.salutation = salutation;
    }

    /** Returns "salutation, name!". */
    String greet(String name) {
        return salutation + ", " + name + "!";
    }
}
