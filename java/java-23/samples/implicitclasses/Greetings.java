/*
 * Sample for JEP 477 (implicitly declared classes and instance main methods, third PREVIEW in
 * Java 23). Run it from the module folder with:
 *
 *     java --enable-preview --source 23 samples/implicitclasses/Greetings.java Ada Duke
 *
 * ImplicitClassLaunchPreviewTest does exactly that.
 *
 * There is no class declaration and there are no imports, yet this compiles:
 *   - List and Collectors come from java.base, which every implicit class imports as a module;
 *   - println comes from java.io.IO, whose static methods are imported automatically.
 *
 * @author Animesh Kumar Dubey
 */

/** A field of the implicit class; used by the instance main below. */
final String salutation = "Hello";

/**
 * Builds one greeting line. Plain methods of the file become methods of the implicit class.
 *
 * @param names who to greet
 * @return e.g. "Hello, Ada and Duke!"
 */
String greet(List<String> names) {
    // List and Collectors without any import: "import module java.base" is implicit here.
    return salutation + ", " + names.stream().collect(Collectors.joining(" and ")) + "!";
}

/**
 * Instance main with the arguments: preferred by the launcher over a main() without parameters.
 *
 * @param args names to greet; "world" when empty
 */
void main(String[] args) {
    List<String> names = args.length == 0 ? List.of("world") : List.of(args);
    println(greet(names));                  // java.io.IO.println, no System.out needed
    println("names greeted: " + names.size());
}
