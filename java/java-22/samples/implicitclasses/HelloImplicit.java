/*
 * Sample for JEP 463 (implicitly declared classes and instance main methods, second PREVIEW
 * in Java 22). Author: Animesh Kumar Dubey
 *
 * There is no class declaration: the compiler creates an "implicitly declared class" named after
 * the file (HelloImplicit) holding the fields and methods below. Run it with:
 *
 *     java --enable-preview --source 22 samples/implicitclasses/HelloImplicit.java Duke
 *
 * ImplicitClassLaunchPreviewTest does exactly that.
 *
 * @author Animesh Kumar Dubey
 */

/** A field of the implicit class. */
final String greeting = "Hello";

/** An ordinary helper method. */
String greet(String name) {
    return greeting + ", " + name + "!";
}

/**
 * Instance main WITH the String[] parameter. In Java 22 a main(String[]) is preferred over a
 * main() whether it is static or not (the Java 21 preview ranked static methods first).
 */
void main(String[] args) {
    System.out.println(greet(args.length > 0 ? args[0] : "world"));
}
