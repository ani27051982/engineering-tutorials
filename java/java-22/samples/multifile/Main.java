/*
 * Sample for JEP 458 (launch multi-file source-code programs, standard in Java 22).
 * Author: Animesh Kumar Dubey
 *
 * Run with:   java samples/multifile/Main.java Ada
 * Main uses Greeter, which lives in Greeter.java next to this file. Before Java 22 the source
 * launcher compiled only the one file you named, so this failed with "cannot find symbol".
 * Since Java 22 the launcher finds and compiles Greeter.java on demand, in memory.
 */

/**
 * Entry point: the file named on the command line.
 *
 * <p>Only this file is passed to {@code java}; Greeter is found next to it.
 *
 * @author Animesh Kumar Dubey
 */
public class Main {

    /** Prints a greeting built by a class from another source file. */
    public static void main(String[] args) {
        String name = args.length > 0 ? args[0] : "world";
        System.out.println(new Greeter("Hello").greet(name));
    }
}
