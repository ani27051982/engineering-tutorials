package com.tutorials.java24.preview.moduleimports;

// Module import declaration (JEP 494, PREVIEW in Java 24, second preview): one line imports every public
// top-level type in every package that java.base exports (java.util, java.util.stream,
// java.nio.file, java.time, ...). There are no other import lines in this file on purpose.
import module java.base;

/**
 * Module import declarations (JEP 494, PREVIEW in Java 24, second preview; standard in Java 25 as
 * JEP 511):
 * {@code import module M;} imports all public top-level types of the packages that module M
 * exports, plus those of the modules M requires transitively.
 *
 * <p>The problem it solves: prototypes and teaching code start with a wall of imports
 * ({@code java.util.*}, {@code java.util.function.*}, {@code java.util.stream.*}, ...). A module
 * import replaces them with one line. The code itself does not have to be in a module: this class
 * is in the unnamed module and still may say {@code import module java.base;}.
 *
 * <p>Rules worth knowing (see {@code samples/moduleimports}, compiled by the integration test):
 * <ul>
 *   <li>Two module imports can bring in two types with the same simple name, e.g.
 *       {@code java.awt.List} (java.desktop) and {@code java.util.List} (java.base). Using
 *       {@code List} is then a compile error "reference to List is ambiguous".</li>
 *   <li>A single-type import ({@code import java.util.List;}) shadows module imports and resolves
 *       the ambiguity. New in this second preview: an on-demand import ({@code import java.util.*;}) also
 *       shadows them.</li>
 *   <li>{@code import module java.sql;} also imports java.xml, because java.sql
 *       {@code requires transitive java.xml}.</li>
 *   <li>New in Java 24: {@code import module java.se;} works, because java.base may now be
 *       required transitively by java.se.</li>
 * </ul>
 * Requires {@code --enable-preview} on JDK 24. [PREVIEW in Java 24, JEP 494]
 *
 * @author Animesh Kumar Dubey
 */
public final class ModuleImportsExample {

    private ModuleImportsExample() {
    }

    /**
     * Groups words by length. {@code Map}, {@code TreeMap}, {@code List} and {@code Collectors}
     * all come from the single module import at the top of the file.
     *
     * @param words input words
     * @return length to words, keys in ascending order
     */
    public static Map<Integer, List<String>> byLength(List<String> words) {
        return words.stream().collect(Collectors.groupingBy(String::length, TreeMap::new, Collectors.toList()));
    }

    /**
     * Joins path segments; {@code Path} (java.nio.file) is also covered by java.base.
     *
     * @param first first segment
     * @param more further segments
     * @return the segments joined with "/" whatever the OS separator is
     */
    public static String joinPath(String first, String... more) {
        Path path = Path.of(first, more);
        // Normalise the separator so the output is the same on Windows and Unix.
        return path.toString().replace('\\', '/');
    }

    /**
     * Lists the packages a module exports, which is exactly what {@code import module} imports.
     *
     * @param moduleName e.g. "java.sql"
     * @return exported package names, sorted
     * @throws IllegalArgumentException if no such module is in the boot layer
     */
    public static List<String> exportedPackages(String moduleName) {
        Module module = ModuleLayer.boot().findModule(moduleName)
                .orElseThrow(() -> new IllegalArgumentException("no module " + moduleName));
        return module.getDescriptor().exports().stream()
                .filter(e -> !e.isQualified()) // qualified exports go only to friends, not to us
                .map(ModuleDescriptor.Exports::source)
                .sorted()
                .toList();
    }

    /**
     * Lists the modules a module requires transitively: their packages come along with
     * {@code import module}.
     *
     * @param moduleName e.g. "java.sql"
     * @return names of transitively required modules, sorted
     */
    public static List<String> transitiveRequires(String moduleName) {
        Module module = ModuleLayer.boot().findModule(moduleName)
                .orElseThrow(() -> new IllegalArgumentException("no module " + moduleName));
        return module.getDescriptor().requires().stream()
                .filter(r -> r.modifiers().contains(ModuleDescriptor.Requires.Modifier.TRANSITIVE))
                .map(ModuleDescriptor.Requires::name)
                .sorted()
                .toList();
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Module import declarations [PREVIEW in Java 24, JEP 494] ==");
        out.println("byLength = " + byLength(List.of("io", "nio", "time", "util", "net")));
        out.println("joinPath = " + joinPath("java", "util", "List.java"));
        out.println("java.sql exports " + exportedPackages("java.sql"));
        out.println("java.sql requires transitive " + transitiveRequires("java.sql"));
        out.println("so `import module java.sql;` also imports javax.xml.* from java.xml");
    }

    /**
     * Runs the demo on the console.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
