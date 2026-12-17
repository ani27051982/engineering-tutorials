package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java11.lambdavar.LambdaVarExample;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.InMemoryCompiler;

/**
 * Unit tests for {@link LambdaVarExample}, including the compiler rules for {@code var} in
 * lambda parameters (checked by compiling small snippets with the JDK compiler).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class LambdaVarExampleTest {

    /** Wraps a lambda expression in a compilable class. */
    private static String classWith(String lambda) {
        return "import java.util.function.*;\n"
                + "public class Snippet {\n"
                + "  BiFunction<Integer, Integer, Integer> f = " + lambda + ";\n"
                + "}\n";
    }

    /** var parameters behave exactly like inferred ones. */
    @Test
    void addsWithVarParameters() {
        assertEquals(5, LambdaVarExample.add(2, 3));
        assertEquals(-1, LambdaVarExample.add(2, -3));
    }

    /** Annotated final var parameter: normal path. */
    @Test
    void shoutsEveryWord() {
        assertEquals(List.of("A!", "BC!"), LambdaVarExample.shout(List.of("a", "bc")));
        assertEquals(List.of(), LambdaVarExample.shout(List.of()));
    }

    /** Error path: the lambda body rejects null. */
    @Test
    void shoutRejectsNull() {
        assertThrows(IllegalArgumentException.class, () -> LambdaVarExample.shout(Arrays.asList("a", null)));
    }

    /** var in a stream lambda. */
    @Test
    void joinsLengths() {
        assertEquals("ab=2, c=1", LambdaVarExample.joinLengths(List.of("ab", "c")));
    }

    /** (var a, var b), annotations and final all compile. */
    @Test
    void validFormsCompile() {
        assertTrue(InMemoryCompiler.errors("Snippet", classWith("(var a, var b) -> a + b")).isEmpty());
        assertTrue(InMemoryCompiler.errors("Snippet", classWith("(final var a, @Deprecated var b) -> a + b")).isEmpty());
    }

    /** Mixing var with an inferred parameter is a compile error. */
    @Test
    void mixingVarAndImplicitDoesNotCompile() {
        assertFalse(InMemoryCompiler.errors("Snippet", classWith("(var a, b) -> a + b")).isEmpty());
    }

    /** Mixing var with an explicit type is a compile error. */
    @Test
    void mixingVarAndExplicitDoesNotCompile() {
        assertFalse(InMemoryCompiler.errors("Snippet", classWith("(var a, Integer b) -> a + b")).isEmpty());
    }

    /** A single var parameter still needs parentheses. */
    @Test
    void varWithoutParenthesesDoesNotCompile() {
        String source = "import java.util.function.*;\n"
                + "public class Snippet { Function<String, String> f = var s -> s; }\n";
        assertFalse(InMemoryCompiler.errors("Snippet", source).isEmpty());
    }
}
