// Simple source file (JEP 495, PREVIEW in Java 24, fourth preview), launched with:
//   java --enable-preview --source 24 samples/simple/Greeting.java
// Author: Animesh Kumar Dubey
//
// No class declaration: the compiler wraps the field and methods in an implicitly declared,
// final class named Greeting. In the Java 24 preview a simple source file automatically
//   * imports every package exported by java.base (as if `import module java.base;`), and
//   * statically imports the methods of java.io.IO, so println(...) needs no qualifier.
// (Java 25 finalised the feature as "compact source files" and changed the second point:
// IO moved to java.lang and must be written IO.println.)

final List<String> releases = List.of("Java 21", "Java 25");

String greet(String who) {
    return "Hello, " + who + "!";
}

void main() {
    println(greet("simple source file"));
    println("LTS releases: " + releases.stream().collect(Collectors.joining(", ")));
    println("implicit class: " + getClass().getName());
}
