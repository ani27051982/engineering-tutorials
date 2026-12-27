package com.tutorials.architectures.boundaries;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Enforces the module boundaries of the modular monolith by reading the source code (the job
 * ArchUnit, jMolecules or Spring Modulith's verifier do in real projects). A boundary that is
 * not checked by a test erodes within months: one "quick" import of another module's
 * internals and the monolith is a big ball of mud again.
 *
 * <p>Rules, for every reference to a {@code com.tutorials.architectures} class (imports and
 * fully qualified names, comments ignored):
 * <ol>
 *   <li>{@code internal-access}: {@code modules.X.internal} may only be used by module X.
 *       Everyone else goes through X's public package (API interfaces, records, factory).</li>
 *   <li>{@code undeclared-dependency}: module A may use module B's API only if A to B is in
 *       {@link #ALLOWED}. The graph has no cycles, so modules can be extracted one by one.</li>
 *   <li>{@code database-handle}: modules may use {@code db.Schema} (their own schema) but not
 *       {@code db.Database} or {@code db.Tx}, which reach every schema, nor {@code db.*}: no cross-module
 *       joins.</li>
 *   <li>{@code platform-dependency}: modules may use only {@code shared}, {@code support} and
 *       {@code db}; never {@code micro}, {@code monolith}, {@code http}, {@code sim}, ... A module
 *       must not know how it is deployed, or the same code could not run both ways.</li>
 * </ol>
 *
 * @author Animesh Kumar Dubey
 */
public final class ModuleDependencyChecker {

    /** The root package. */
    public static final String BASE = "com.tutorials.architectures";

    /** Which modules each module may call (through their public API). */
    public static final Map<String, Set<String>> ALLOWED = Map.of(
            "catalog", Set.of(),
            "inventory", Set.of(),
            "payments", Set.of(),
            "cart", Set.of("catalog"),
            "orders", Set.of("catalog", "cart", "inventory", "payments"));

    private static final Set<String> MODULE_MAY_USE = Set.of("shared", "support", "db");
    private static final Set<String> FORBIDDEN_DB_CLASSES = Set.of("Database", "Tx");
    private static final Pattern REF = Pattern.compile(
            "\\bcom\\.tutorials\\.architectures((?:\\.[A-Za-z_][A-Za-z0-9_]*)+)");
    private static final Pattern PACKAGE = Pattern.compile("^\\s*package\\s+([\\w.]+)\\s*;", Pattern.MULTILINE);

    /**
     * One broken rule.
     *
     * @param file      source file
     * @param line      1-based line
     * @param module    the module the file belongs to, or {@code -} for non-module code
     * @param reference the referenced name
     * @param rule      which rule
     */
    public record Violation(String file, int line, String module, String reference, String rule) {
        @Override
        public String toString() {
            return file + ":" + line + " [" + rule + "] " + module + " -> " + reference;
        }
    }

    /**
     * Result of a check.
     *
     * @param files      files read
     * @param violations broken rules, in file and line order
     * @param edges      module to the other modules it actually uses
     */
    public record Report(int files, List<Violation> violations, Map<String, Set<String>> edges) {
    }

    private ModuleDependencyChecker() {
    }

    /**
     * Checks every {@code .java} file under a source root.
     *
     * @param sourceRoot for example {@code src/main/java}
     * @return the report
     */
    public static Report check(Path sourceRoot) {
        Map<String, String> sources = new TreeMap<>();
        try (Stream<Path> files = Files.walk(sourceRoot)) {
            for (Path p : files.filter(f -> f.toString().endsWith(".java")).sorted().toList()) {
                sources.put(sourceRoot.relativize(p).toString().replace('\\', '/'), Files.readString(p));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return checkSources(sources);
    }

    /**
     * Checks source texts.
     *
     * @param sources file name to source
     * @return the report
     */
    public static Report checkSources(Map<String, String> sources) {
        List<Violation> violations = new ArrayList<>();
        Map<String, Set<String>> edges = new TreeMap<>();
        for (Map.Entry<String, String> e : new TreeMap<>(sources).entrySet()) {
            String code = stripComments(e.getValue());
            Matcher pm = PACKAGE.matcher(code);
            String pkg = pm.find() ? pm.group(1) : "";
            String module = moduleOf(pkg);
            if (module != null) {
                edges.computeIfAbsent(module, k -> new TreeSet<>());
            }
            Matcher m = REF.matcher(code);
            while (m.find()) {
                if (m.start() == pm.start(1)) {
                    continue; // the package declaration itself
                }
                String[] parts = m.group(1).substring(1).split("\\.");
                String rule = judge(module, parts, edges);
                if (rule != null) {
                    violations.add(new Violation(e.getKey(), lineOf(code, m.start()), module == null ? "-" : module,
                            BASE + m.group(1), rule));
                }
            }
        }
        return new Report(sources.size(), violations, edges);
    }

    private static String judge(String module, String[] parts, Map<String, Set<String>> edges) {
        String top = parts[0];
        if (top.equals("modules") && parts.length >= 2) {
            String target = parts[1];
            boolean internal = parts.length >= 3 && parts[2].equals("internal");
            if (internal && !target.equals(module)) {
                return "internal-access";
            }
            if (module != null && !target.equals(module)) {
                if (!ALLOWED.getOrDefault(module, Set.of()).contains(target)) {
                    return "undeclared-dependency";
                }
                edges.get(module).add(target);
            }
            return null;
        }
        if (module == null) {
            return null;
        }
        if (!MODULE_MAY_USE.contains(top)) {
            return "platform-dependency";
        }
        // parts is just "db" for the wildcard import db.*, which brings in Database and Tx too
        if (top.equals("db") && (parts.length == 1 || FORBIDDEN_DB_CLASSES.contains(parts[1]))) {
            return "database-handle";
        }
        return null;
    }

    /**
     * The module a package belongs to.
     *
     * @param pkg a package name
     * @return the module name, or null for non-module code
     */
    public static String moduleOf(String pkg) {
        String prefix = BASE + ".modules.";
        if (!pkg.startsWith(prefix)) {
            return null;
        }
        String rest = pkg.substring(prefix.length());
        int dot = rest.indexOf('.');
        return dot < 0 ? rest : rest.substring(0, dot);
    }

    /**
     * Cycles in a dependency graph (each reported once, as a path that returns to its start).
     *
     * @param graph node to the nodes it depends on
     * @return the cycles found
     */
    public static List<List<String>> cycles(Map<String, Set<String>> graph) {
        List<List<String>> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String start : new TreeSet<>(graph.keySet())) {
            walk(graph, start, new ArrayList<>(List.of(start)), out, seen);
        }
        return out;
    }

    private static void walk(Map<String, Set<String>> g, String node, List<String> path, List<List<String>> out,
                             Set<String> seen) {
        for (String next : new TreeSet<>(g.getOrDefault(node, Set.of()))) {
            if (next.equals(path.get(0))) {
                List<String> cycle = new ArrayList<>(path);
                cycle.add(next);
                String key = new TreeSet<>(path).toString();
                if (seen.add(key)) {
                    out.add(cycle);
                }
            } else if (!path.contains(next) && next.compareTo(path.get(0)) > 0) {
                path.add(next);
                walk(g, next, path, out, seen);
                path.remove(path.size() - 1);
            }
        }
    }

    private static int lineOf(String code, int offset) {
        int line = 1;
        for (int i = 0; i < offset; i++) {
            if (code.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }

    /** Blanks out comments and string literals, keeping newlines so line numbers stay right. */
    static String stripComments(String s) {
        StringBuilder out = new StringBuilder(s.length());
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '/' && i + 1 < s.length() && s.charAt(i + 1) == '/') {
                while (i < s.length() && s.charAt(i) != '\n') {
                    out.append(' ');
                    i++;
                }
            } else if (c == '/' && i + 1 < s.length() && s.charAt(i + 1) == '*') {
                int end = s.indexOf("*/", i + 2);
                end = end < 0 ? s.length() : end + 2;
                for (; i < end; i++) {
                    out.append(s.charAt(i) == '\n' ? '\n' : ' ');
                }
            } else if (c == '"') {
                out.append(' ');
                i++;
                while (i < s.length() && s.charAt(i) != '"' && s.charAt(i) != '\n') {
                    if (s.charAt(i) == '\\') {
                        out.append(' ');
                        i++;
                    }
                    if (i < s.length()) {
                        out.append(' ');
                        i++;
                    }
                }
                if (i < s.length()) {
                    out.append(s.charAt(i) == '\n' ? '\n' : ' ');
                    i++;
                }
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }
}
