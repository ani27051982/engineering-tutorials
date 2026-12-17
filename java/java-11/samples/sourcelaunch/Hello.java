/**
 * Sample for JEP 330 (Java 11): a whole program in one source file, run without javac.
 *
 * <p>Run it from the java-11 folder with {@code java samples/sourcelaunch/Hello.java Ada}.
 * The launcher compiles the file in memory and runs the main method of the FIRST top-level
 * class; no .class file is written to disk. A single file may hold more than one class
 * (see {@link Greeter} below), which is handy for small scripts.
 *
 * @author Animesh Kumar Dubey
 */
public class Hello {

    /** Entry point: greets every name given on the command line, or "world" when there is none. */
    public static void main(String[] args) {
        // args holds what comes AFTER the file name on the command line.
        if (args.length == 0) {
            System.out.println(Greeter.greet("world"));
            return;
        }
        for (String name : args) {
            System.out.println(Greeter.greet(name));
        }
    }
}

/**
 * A second top-level class in the same file: allowed in source-launch mode because the
 * launcher compiles the file as one unit.
 *
 * @author Animesh Kumar Dubey
 */
class Greeter {

    /** Builds the greeting text. */
    static String greet(String name) {
        return "Hello, " + name + "! (launched from source)";
    }
}
