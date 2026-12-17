/*
 * Sample for JEP 445 (PREVIEW in Java 21): an ordinary named class whose entry point is an
 * instance main method that takes the arguments.
 * Author: Animesh Kumar Dubey
 *
 *     java --enable-preview --source 21 samples/instancemain/InstanceMainLauncher.java a b
 */

/**
 * A named class whose entry point is an instance main method.
 *
 * <p>Instance main methods are not limited to unnamed classes: the launcher creates this class
 * with its no-arg constructor and then calls {@code main(String[])} on the instance.
 *
 * @author Animesh Kumar Dubey
 */
class InstanceMainLauncher {

    /** Instance state is available because the launcher creates an instance first. */
    private final String prefix = "args:";

    /** Not static, not public: the launcher instantiates the class with its no-arg constructor. */
    void main(String[] args) {
        System.out.println(prefix + " " + String.join(",", args));
    }
}
