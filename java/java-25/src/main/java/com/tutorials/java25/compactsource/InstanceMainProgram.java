package com.tutorials.java25.compactsource;

/**
 * A complete program whose entry point is an <em>instance</em> {@code main} with no parameters,
 * final in Java 25 (JEP 512). This class is a launch target, not an example class: the demo and
 * the integration test start it with {@code java -cp target/classes ...InstanceMainProgram}.
 *
 * <p>The launch protocol in Java 25 (JLS 12.1.4): the launcher looks for
 * {@code void main(String[])}, then for {@code void main()}. Static or instance makes no
 * difference to the choice, and an inherited method counts as much as a declared one. For an
 * instance main it calls the class's non-private no-argument constructor first, so fields are
 * initialised as usual. Neither the class nor the method has to be public any more, but a private
 * one is not a candidate.
 *
 * <p>{@link IO} is the new {@code java.lang.IO} class (JEP 512): simple console output and input
 * without {@code System.out} or a {@code Scanner}. It lives in {@code java.lang}, so no import is
 * needed in any Java file.
 *
 * @author Animesh Kumar Dubey
 */
class InstanceMainProgram {

    // An ordinary instance field: the launcher creates the object before calling main(),
    // so this initialiser has already run when main() reads it.
    private final String greeting = "Hello from an instance main method";

    /** Entry point: not static, not public, no String[] parameter (all allowed since Java 25). */
    void main() {
        IO.println(greeting);
        // `this` exists here, which is the point of instance main: beginners can call
        // instance methods without learning about static first.
        IO.println("launched as an instance of " + getClass().getSimpleName());
    }
}
