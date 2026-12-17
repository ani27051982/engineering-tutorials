package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import support.Jdk;

/**
 * Integration checks of the Java 9 language rules (JEP 213, "Milling Project Coin", and private
 * interface methods) by compiling small sources with the real javac: what compiles with
 * {@code --release 9}, and what javac rejects.
 *
 * <p>These are compile-time features, so the honest test is the compiler's verdict. Comparing
 * with {@code --release 8} shows which rules are new in 9.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class CompilerChecksIntegrationTest {

    private static final String PRIVATE_INTERFACE_METHOD =
            "public class Pim {\n"
            + "  interface Greeter {\n"
            + "    default String hi(String n) { return wrap(n); }\n"
            + "    private String wrap(String n) { return \"<\" + n + \">\"; }\n"
            + "  }\n"
            + "}\n";

    @Test
    void privateInterfaceMethodsCompileOnlyFromJava9(@TempDir Path tmp) throws Exception {
        assertEquals(0, Jdk.compileSnippet(tmp, "Pim", PRIVATE_INTERFACE_METHOD, "--release", "9").exitCode);
        Jdk.Result on8 = Jdk.compileSnippet(tmp, "Pim", PRIVATE_INTERFACE_METHOD, "--release", "8", "-Xlint:-options");
        assertNotEquals(0, on8.exitCode, "Java 8 had no private interface methods");
    }

    @Test
    void underscoreIsNoLongerAnIdentifier(@TempDir Path tmp) throws Exception {
        Jdk.Result r = Jdk.compileSnippet(tmp, "Under", "public class Under { int _ = 1; }", "--release", "9");
        assertNotEquals(0, r.exitCode);
        assertTrue(r.output.contains("_"), r.output);
    }

    @Test
    void tryWithResourcesAcceptsEffectivelyFinalVariables(@TempDir Path tmp) throws Exception {
        String ok = "import java.io.*;\n"
                + "public class Twr {\n"
                + "  static String read(Reader r) throws IOException {\n"
                + "    try (r) { return String.valueOf((char) r.read()); }\n"
                + "  }\n"
                + "}\n";
        assertEquals(0, Jdk.compileSnippet(tmp, "Twr", ok, "--release", "9").exitCode);
        String reassigned = "import java.io.*;\n"
                + "public class Twr2 {\n"
                + "  static void read(Reader r) throws IOException {\n"
                + "    r = new StringReader(\"x\");\n" // no longer effectively final
                + "    try (r) { r.read(); }\n"
                + "  }\n"
                + "}\n";
        assertNotEquals(0, Jdk.compileSnippet(tmp, "Twr2", reassigned, "--release", "9").exitCode);
    }

    @Test
    void diamondWorksWithAnonymousClasses(@TempDir Path tmp) throws Exception {
        String src = "import java.util.*;\n"
                + "public class Dia {\n"
                + "  Comparator<String> c = new Comparator<>() {\n"
                + "    public int compare(String a, String b) { return a.length() - b.length(); }\n"
                + "  };\n"
                + "}\n";
        assertEquals(0, Jdk.compileSnippet(tmp, "Dia", src, "--release", "9").exitCode);
        assertNotEquals(0, Jdk.compileSnippet(tmp, "Dia", src, "--release", "8", "-Xlint:-options").exitCode);
    }

    @Test
    void safeVarargsAllowedOnPrivateButNotOnOverridableMethods(@TempDir Path tmp) throws Exception {
        String priv = "import java.util.*;\n"
                + "public class Sv {\n"
                + "  @SafeVarargs private final <T> List<T> of(T... xs) { return Arrays.asList(xs); }\n"
                + "  @SafeVarargs private <T> int count(T... xs) { return xs.length; }\n"
                + "}\n";
        assertEquals(0, Jdk.compileSnippet(tmp, "Sv", priv, "--release", "9").exitCode);
        String overridable = "public class Sv2 {\n"
                + "  @SafeVarargs public <T> int count(T... xs) { return xs.length; }\n"
                + "}\n";
        Jdk.Result r = Jdk.compileSnippet(tmp, "Sv2", overridable, "--release", "9");
        assertNotEquals(0, r.exitCode, "a public non-final instance method may be overridden unsafely");
        assertTrue(r.output.contains("SafeVarargs"), r.output);
    }
}
