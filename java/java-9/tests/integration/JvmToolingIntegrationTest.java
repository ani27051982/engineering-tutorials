package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java9.jvm.StringConcatExample;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.spi.ToolProvider;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import support.Jdk;

/**
 * Runnable checks for Java 9's JVM / tooling changes that have no library API: unified JVM
 * logging (JEP 158), G1 as a first-class collector (JEP 248), compact strings (JEP 254), indified
 * string concatenation (JEP 280) and the new launcher options of the module system (JEP 261), plus
 * the JDK 9 version string (JEP 223).
 *
 * <p>The flag tests launch a child JVM from the same JDK ({@code java.home}) with the flag under
 * test and check what it prints; the concatenation tests read the bytecode with javap. Nothing is assumed about the machine's
 * default collector, which depends on CPU and memory.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class JvmToolingIntegrationTest {

    @Test
    void unifiedLoggingReportsTheChosenCollector() throws Exception {
        // -Xlog:<tags>=<level> replaces the zoo of -XX:+PrintGC* flags.
        Jdk.Result r = Jdk.java("-XX:+UseG1GC", "-Xlog:gc=info", "-version");
        assertEquals(0, r.exitCode, r.output);
        assertTrue(r.output.contains("Using G1"), r.output);
    }

    @Test
    void unifiedLoggingRejectsUnknownTags() throws Exception {
        Jdk.Result r = Jdk.java("-Xlog:nosuchtag", "-version");
        assertTrue(r.exitCode != 0 || r.output.toLowerCase().contains("invalid"), r.output);
    }

    @Test
    void compactStringsCanBeSwitchedOff() throws Exception {
        // The flag exists since 9; turning it off changes memory use, never program results: the
        // demo, with one Latin-1 and one mixed string, prints the same lines either way.
        String classes = codeSource(StringConcatExample.class);
        Jdk.Result on = Jdk.java("-cp", classes, StringConcatExample.class.getName());
        Jdk.Result off = Jdk.java("-XX:-CompactStrings", "-cp", classes, StringConcatExample.class.getName());
        assertEquals(0, off.exitCode, off.output);
        assertTrue(on.output.contains("item pen x3!"), on.output);
        assertEquals(on.output, off.output);
    }

    @Test
    void compactStringsStoreLatinTextInHalfTheBytes(@TempDir Path dir) throws Exception {
        // String.value is private; --add-opens lets the snippet look at the array behind the text.
        Jdk.Result compiled = Jdk.compileSnippet(dir, "StringBytes",
                "public class StringBytes {\n"
                + "    public static void main(String[] args) throws Exception {\n"
                + "        System.out.print(\"latin \" + bytes(\"hello\") + \", euro \" + bytes(\"hell\\u20ac\"));\n"
                + "    }\n"
                + "    static int bytes(String text) throws Exception {\n"
                + "        java.lang.reflect.Field value = String.class.getDeclaredField(\"value\");\n"
                + "        value.setAccessible(true);\n"
                + "        return ((byte[]) value.get(text)).length;\n"
                + "    }\n"
                + "}\n");
        assertEquals(0, compiled.exitCode, compiled.output);
        String out = dir.resolve("out-StringBytes").toString();
        String open = "--add-opens=java.base/java.lang=ALL-UNNAMED";
        assertEquals("latin 5, euro 10", Jdk.java(open, "-cp", out, "StringBytes").output);
        assertEquals("latin 10, euro 10", Jdk.java("-XX:-CompactStrings", open, "-cp", out, "StringBytes").output);
    }

    @Test
    void concatenationCompilesToOneInvokedynamic() throws Exception {
        String label = method(javap(codeSource(StringConcatExample.class), StringConcatExample.class.getName()), "label(");
        assertEquals(1, label.split("invokedynamic", -1).length - 1, label);
        assertTrue(label.contains("makeConcatWithConstants"), label);
        assertFalse(label.contains("StringBuilder"), label);
    }

    @Test
    void theSameConcatenationForJava8UsesAStringBuilder(@TempDir Path dir) throws Exception {
        Jdk.Result compiled = Jdk.compileSnippet(dir, "Label",
                "public class Label { static String label(String n, int c) { return \"item \" + n + \" x\" + c + \"!\"; } }",
                "--release", "8");
        assertEquals(0, compiled.exitCode, compiled.output);
        String label = method(javap(dir.resolve("out-Label").toString(), "Label"), "label(");
        assertTrue(label.contains("java/lang/StringBuilder.append"), label);
        assertFalse(label.contains("invokedynamic"), label);
    }

    /** The classes folder a class was loaded from, for a child JVM's or javap's -cp. */
    private static String codeSource(Class<?> type) throws URISyntaxException {
        return Paths.get(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    }

    /** Runs the JDK's own {@code javap -c -p} through {@link ToolProvider}, itself new in Java 9. */
    private static String javap(String classPath, String className) {
        StringWriter out = new StringWriter();
        PrintWriter writer = new PrintWriter(out);
        int exit = ToolProvider.findFirst("javap").get().run(writer, writer, "-c", "-p", "-cp", classPath, className);
        writer.flush();
        assertEquals(0, exit, out.toString());
        return out.toString();
    }

    /** Cuts one method out of a javap listing, where a blank line follows every method. */
    private static String method(String listing, String signature) {
        for (String block : listing.replace("\r\n", "\n").split("\n\n")) {
            if (block.contains(signature)) {
                return block;
            }
        }
        throw new AssertionError(signature + " not found in\n" + listing);
    }

    @Test
    void versionOutputUsesTheNewScheme() throws Exception {
        Jdk.Result r = Jdk.java("--version"); // GNU-style long option, new in 9, prints to stdout
        assertEquals(0, r.exitCode, r.output);
        int feature = Runtime.version().major();
        assertTrue(r.output.contains(" " + feature), r.output);
        assertTrue(!r.output.contains("1." + feature + ".0"), "no more 1.x version numbers: " + r.output);
    }
}
