/*
 * Sample for JEP 445 (unnamed classes and instance main methods, PREVIEW in Java 21).
 * Author: Animesh Kumar Dubey
 *
 * This whole file is an "unnamed class": there is no class declaration, just fields and methods.
 * The compiler wraps them in a class it names after the file, and the launcher calls the
 * instance method main() below. Run it with:
 *
 *     java --enable-preview --source 21 samples/instancemain/HelloUnnamed.java
 *
 * The integration test SourceLauncherIntegrationTest does exactly that.
 *
 * @author Animesh Kumar Dubey
 */

/** A field of the unnamed class: top-level declarations become members. */
String greeting = "Hello from an unnamed class";

/** A helper method; methods can call each other as usual. */
String shout(String text) {
    return text.toUpperCase(java.util.Locale.ROOT) + "!";
}

/** Instance main: no public, no static, no String[] parameter needed. */
void main() {
    System.out.println(greeting);
    System.out.println(shout("no boilerplate"));
}
