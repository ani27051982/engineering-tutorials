package com.tutorials.java9.jshell;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;
import jdk.jshell.JShell;
import jdk.jshell.Snippet;
import jdk.jshell.SnippetEvent;
import jdk.jshell.SourceCodeAnalysis;

/**
 * JShell, the Java REPL (JEP 222, Standard tool in Java 9), used through its public API
 * {@code jdk.jshell}.
 *
 * <p>The {@code jshell} command lets you type Java statements, expressions, methods and classes and
 * see results immediately, without a class, a {@code main} method or a compile step: ideal for
 * learning APIs and trying ideas. The same engine is a library: {@link JShell} evaluates snippets
 * and returns {@link SnippetEvent}s with each snippet's value and status, and
 * {@link SourceCodeAnalysis} tells whether input is a complete statement (IDE and notebook kernels
 * use this).
 *
 * <p>This lesson runs JShell in-process with the "local" execution engine (fast, no second JVM).
 * Try the interactive tool too: {@code jshell}, then {@code /help}, {@code /vars},
 * {@code /methods}, {@code /exit}.
 *
 * @author Animesh Kumar Dubey
 */
public final class JShellApiExample {

    private JShellApiExample() {
    }

    /**
     * Evaluates snippets in one JShell session, in order, like typing them at the prompt.
     *
     * @param snippets Java source snippets
     * @return "snippet =&gt; value [status]" for each
     */
    public static List<String> evaluate(String... snippets) {
        List<String> out = new ArrayList<>();
        try (JShell shell = JShell.builder().executionEngine("local").build()) {
            for (String src : snippets) {
                for (SnippetEvent e : shell.eval(src)) {
                    // Each eval can produce several events (e.g. a redefinition updates dependents);
                    // we report the event for the snippet we just typed.
                    if (e.causeSnippet() == null) {
                        String value = e.exception() != null
                                ? "threw " + e.exception().getClass().getSimpleName()
                                : e.value();
                        out.add(src + " => " + value + " [" + e.status() + "]");
                    }
                }
            }
        }
        return out;
    }

    /**
     * Asks the analyzer whether input is complete, as a REPL does before evaluating.
     *
     * @param input partial or full source
     * @return the completeness classification
     */
    public static SourceCodeAnalysis.Completeness completeness(String input) {
        try (JShell shell = JShell.builder().executionEngine("local").build()) {
            return shell.sourceCodeAnalysis().analyzeCompletion(input).completeness();
        }
    }

    /**
     * Lists the variables a session defined, like the /vars command.
     *
     * @return "type name = value" for each active variable, in definition order
     */
    public static List<String> vars() {
        List<String> out = new ArrayList<>();
        try (JShell shell = JShell.builder().executionEngine("local").build()) {
            shell.eval("int width = 6;");
            shell.eval("int height = 7;");
            shell.eval("String label = \"area\";");
            shell.variables().filter(v -> shell.status(v) == Snippet.Status.VALID)
                    .forEach(v -> out.add(v.typeName() + " " + v.name() + " = " + shell.varValue(v)));
        }
        return out;
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== JShell API (JEP 222, Standard in Java 9) ==");
        for (String line : evaluate(
                "int x = 6 * 7;",
                "x + 1",
                "String twice(String s) { return s + s; }",
                "twice(\"ab\")",
                // A session built through the API starts with NO imports (the jshell tool adds
                // java.util.*, java.util.stream.* ... through its default startup script), so
                // this first attempt is REJECTED: "List" and "Collectors" are unknown names.
                "List.of(3, 1, 2).stream().sorted().collect(Collectors.toList())",
                "import java.util.*;",
                "import java.util.stream.*;",
                // Same snippet after the imports: now VALID and the value is the sorted list.
                "List.of(3, 1, 2).stream().sorted().collect(Collectors.toList())",
                // A runtime exception does not kill the session: the event carries it instead.
                "Integer.parseInt(\"oops\")")) {
            out.println(line);
        }
        out.println("completeness of 'int y = ' : " + completeness("int y = "));
        out.println("completeness of 'int y = 1;' : " + completeness("int y = 1;"));
        out.println("/vars: " + vars());
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
