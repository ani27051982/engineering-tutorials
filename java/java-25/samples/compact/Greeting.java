// Compact source file (JEP 512, final in Java 25), launched with: java samples/compact/Greeting.java
// Author: Animesh Kumar Dubey
//
// There is no class declaration in this file. The compiler wraps the top-level field and
// methods in an implicitly declared, final class named after the file (Greeting) in the unnamed
// package. Such a class cannot be referenced by name from other code, it is a program, not a
// library.
//
// A compact source file automatically imports every public top-level type of every package
// exported by the java.base module (as if it said `import module java.base;`), which is why
// List and Collectors below need no import statement. java.lang.IO is not statically imported:
// write IO.println, not println (that changed between the previews and Java 25).

// A top-level field becomes an instance field of the implicit class.
final List<String> releases = List.of("Java 21", "Java 25");

// A helper method; also an instance member, called from main without any `static`.
String greet(String who) {
    return "Hello, " + who + "!";
}

// The entry point: an instance main without parameters.
void main() {
    IO.println(greet("compact source file"));
    IO.println("LTS releases: " + releases.stream().collect(Collectors.joining(", ")));
    IO.println("implicit class: " + getClass().getName());
}
