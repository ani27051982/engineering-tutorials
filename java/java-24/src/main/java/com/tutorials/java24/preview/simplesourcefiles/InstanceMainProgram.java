package com.tutorials.java24.preview.simplesourcefiles;

/**
 * A launch target whose entry point is an instance {@code main()} (JEP 495, PREVIEW in Java 24).
 * Launched by the demo and the integration test with
 * {@code java --enable-preview -cp target/classes ...InstanceMainProgram}.
 *
 * <p>Launch protocol: if there is no {@code static void main(String[])}, the launcher accepts a
 * static {@code main()} without parameters, or an instance {@code main(String[])} / {@code main()},
 * creating the object with the no-argument constructor first.
 *
 * <p>{@code java.io.IO} (preview in 24) offers {@code println}, {@code print} and
 * {@code readln}; in a normal class like this one it is called with its class name.
 * [PREVIEW in Java 24, JEP 495]
 *
 * @author Animesh Kumar Dubey
 */
class InstanceMainProgram {

    private final String greeting = "Hello from an instance main method";

    /** Instance entry point: not static, not public, no parameters. */
    void main() {
        java.io.IO.println(greeting);
        java.io.IO.println("launched as an instance of " + getClass().getSimpleName());
    }
}
