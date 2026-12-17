package com.tutorials.java23.preview.moduleimports;

// JEP 476 (PREVIEW in Java 23): one line imports every public top-level type of every package
// that the module exports. "import module java.base;" alone covers java.util, java.util.stream,
// java.io, java.nio.file, java.time, ... (over fifty packages), so this file needs no other imports for them.
import module java.base;
import module java.sql;

// Both java.base (java.util.Date) and java.sql (java.sql.Date) export a type called Date, so the
// simple name "Date" would be ambiguous. A single-type import always wins over module imports and
// resolves the clash. Without this line, any use of "Date" below is a compile error.
import java.sql.Date;

// A less obvious clash: java.sql requires java.xml transitively, so "import module java.sql" also
// imports javax.xml.datatype.Duration, which collides with java.time.Duration from java.base.
// Same fix: name the one you mean.
import java.time.Duration;

/**
 * Module import declarations (JEP 476, <strong>PREVIEW in Java 23</strong>, first preview; second
 * preview in 24, final in 25).
 *
 * <p>{@code import module M;} imports, on demand, all public top-level types in the packages that
 * module {@code M} exports, plus the packages exported by modules that {@code M} requires
 * transitively ({@code import module java.sql;} therefore also brings in {@code java.xml} types
 * like {@code javax.xml.transform.Source}). It works in ordinary classes on the class path: the
 * importing code does not have to be in a module itself.
 *
 * <p>The problem it solves: long import lists for widely used APIs, and beginners having to
 * learn which package {@code List} or {@code Path} lives in before they can write a program.
 * Mistakes to watch for:
 * <ul>
 *   <li>ambiguity: two imported modules can export the same simple name ({@code Date},
 *       {@code List} from {@code java.awt}); fix it with a single-type import;</li>
 *   <li>it is still an on-demand import: explicit single-type imports take precedence, and a type
 *       declared in your own package shadows everything imported;</li>
 *   <li>the module must be readable: on the class path every module in the boot layer is.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class ModuleImportsExample {

    /** Marker printed by the demo. */
    public static final String STATUS = "[PREVIEW in Java 23, JEP 476]";

    private ModuleImportsExample() {
    }

    /**
     * Uses {@code List}, {@code Map}, {@code TreeMap} and {@code Collectors} without importing any
     * of them explicitly: {@code import module java.base} covers all four.
     *
     * @param words words to group
     * @return words grouped by first letter, keys sorted
     */
    public static Map<Character, List<String>> groupByInitial(List<String> words) {
        return words.stream()
                .collect(Collectors.groupingBy(w -> w.charAt(0), TreeMap::new, Collectors.toList()));
    }

    /**
     * Uses {@code Path} (java.nio.file) with no per-package import, and {@code Duration}, which
     * needs the explicit {@code import java.time.Duration;} at the top to beat
     * {@code javax.xml.datatype.Duration} (see the comment there).
     *
     * @param path a relative path
     * @param seconds a duration in seconds
     * @return a short description
     */
    public static String mixedPackages(String path, long seconds) {
        Path p = Path.of(path);
        Duration d = Duration.ofSeconds(seconds);
        return "file=" + p.getFileName() + " timeout=" + d;
    }

    /**
     * Uses {@code java.sql.Date}, chosen over {@code java.util.Date} by the single-type import.
     *
     * @param isoDate a date like "2024-09-17"
     * @return the SQL date's class name and value
     */
    public static String sqlDate(String isoDate) {
        Date date = Date.valueOf(isoDate); // java.sql.Date.valueOf: java.util.Date has no such method
        return date.getClass().getName() + " " + date;
    }

    /**
     * Lists what {@code import module java.sql;} brings in: the packages the module exports.
     * Read at run time from the module descriptor; sorted for stable output.
     *
     * @param moduleName a module in the boot layer
     * @return its exported packages, sorted
     */
    public static List<String> exportedPackages(String moduleName) {
        Module module = ModuleLayer.boot().findModule(moduleName)
                .orElseThrow(() -> new IllegalArgumentException("no module " + moduleName));
        return module.getDescriptor().exports().stream()
                .filter(e -> !e.isQualified())        // qualified exports are for named friends only
                .map(ModuleDescriptor.Exports::source)
                .sorted()
                .toList();
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Module import declarations " + STATUS + " ==");
        out.println("import module java.base; import module java.sql; import java.sql.Date;");
        out.println("groupByInitial = " + groupByInitial(List.of("apple", "avocado", "banana", "cherry")));
        out.println("mixedPackages = " + mixedPackages("logs/app.log", 90));
        out.println("sqlDate = " + sqlDate("2024-09-17"));
        out.println("java.sql exports " + exportedPackages("java.sql"));
    }

    /**
     * Runs the demo on the console.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
