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
 * Integration checks of the {@code var} rules (JEP 286) with the real compiler: every place
 * where {@code var} is legal compiles with {@code --release 10}, and every place the JEP rules
 * out is a compile error. {@code --release 9} shows that {@code var} is new in 10.
 *
 * <p>{@code var} is a compile-time feature, so javac's verdict is the honest test. Each snippet
 * is a complete class written to a temp folder and compiled through {@code ToolProvider}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class CompilerRulesIntegrationTest {

    /** Wraps statements in a method body of a class called name. */
    private static String inMethod(String name, String body) {
        return "import java.util.*;\npublic class " + name + " {\n  void m() throws Exception {\n" + body + "\n  }\n}\n";
    }

    private static Jdk.Result compile(Path tmp, String name, String source) throws Exception {
        return Jdk.compileSnippet(tmp, name, source, "--release", "10");
    }

    @Test
    void legalUsesCompile(@TempDir Path tmp) throws Exception {
        String body = "    var list = new ArrayList<String>();\n"
                + "    for (var i = 0; i < 3; i++) { list.add(\"x\" + i); }\n"
                + "    for (var s : list) { s.length(); }\n"
                + "    try (var r = new java.io.StringReader(\"x\")) { r.read(); }\n"
                + "    var anon = new Object() { int n = 1; };\n"
                + "    int n = anon.n;\n"
                + "    var var = 1;\n"; // var as a variable name is fine
        Jdk.Result r = compile(tmp, "Legal", inMethod("Legal", body));
        assertEquals(0, r.exitCode, r.output);
    }

    @Test
    void varIsNewInJava10(@TempDir Path tmp) throws Exception {
        Jdk.Result r = Jdk.compileSnippet(tmp, "Old", inMethod("Old", "    var x = 1;"), "--release", "9");
        assertNotEquals(0, r.exitCode, "javac 9 rules do not know var");
    }

    @Test
    void varWithoutInitializerIsRejected(@TempDir Path tmp) throws Exception {
        Jdk.Result r = compile(tmp, "NoInit", inMethod("NoInit", "    var x;\n    x = 1;"));
        assertNotEquals(0, r.exitCode);
        assertTrue(r.output.contains("var"), r.output);
    }

    @Test
    void varInitializedWithNullIsRejected(@TempDir Path tmp) throws Exception {
        assertNotEquals(0, compile(tmp, "Nul", inMethod("Nul", "    var x = null;")).exitCode);
    }

    @Test
    void varWithArrayInitializerIsRejected(@TempDir Path tmp) throws Exception {
        assertNotEquals(0, compile(tmp, "Arr", inMethod("Arr", "    var a = {1, 2};")).exitCode);
        // With an explicit array creation expression it is fine.
        assertEquals(0, compile(tmp, "Arr2", inMethod("Arr2", "    var a = new int[] {1, 2};")).exitCode);
    }

    @Test
    void varWithLambdaNeedsATargetType(@TempDir Path tmp) throws Exception {
        assertNotEquals(0, compile(tmp, "Lam", inMethod("Lam", "    var f = () -> 1;")).exitCode);
        assertNotEquals(0, compile(tmp, "Ref", inMethod("Ref", "    var f = String::length;")).exitCode);
    }

    @Test
    void varFieldsParametersAndReturnTypesAreRejected(@TempDir Path tmp) throws Exception {
        assertNotEquals(0, compile(tmp, "Fld", "public class Fld { var x = 1; }").exitCode);
        assertNotEquals(0, compile(tmp, "Par", "public class Par { void m(var x) { } }").exitCode);
        assertNotEquals(0, compile(tmp, "Ret", "public class Ret { var m() { return 1; } }").exitCode);
    }

    @Test
    void varLambdaParametersAreJava11Only(@TempDir Path tmp) throws Exception {
        String src = inMethod("LamPar",
                "    java.util.function.BinaryOperator<Integer> add = (var a, var b) -> a + b;");
        assertNotEquals(0, compile(tmp, "LamPar", src).exitCode, "JEP 323 arrived in Java 11");
    }

    @Test
    void aTypeNamedVarIsRejected(@TempDir Path tmp) throws Exception {
        Jdk.Result r = compile(tmp, "Holder", "public class Holder { static class var { } }");
        assertNotEquals(0, r.exitCode, "var is a reserved type name");
    }

    @Test
    void varIsStillStaticallyTyped(@TempDir Path tmp) throws Exception {
        // Once inferred as String, the variable cannot hold an Integer.
        assertNotEquals(0, compile(tmp, "Stat", inMethod("Stat", "    var s = \"text\";\n    s = 42;")).exitCode);
    }
}
