package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import com.tutorials.java14.records.RecordsExample.Employee;
import com.tutorials.java14.records.RecordsExample.Point;
import com.tutorials.java14.textblocks.TextBlocksSecondPreviewExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.InMemoryCompiler;

/**
 * Regression tests for the PREVIEW features of Java 14, including two rules of the first previews
 * that later releases relaxed (so they are easy to "fix" by accident when code is moved between
 * versions): canonical constructors must be public, and pattern variables are final.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class PreviewBehaviourRegressionTest {

    /** javac options for snippets that use this release's preview features. */
    private static final String[] PREVIEW = {"--enable-preview", "--release", "14"};

    /** The generated toString format: Name[component=value, ...]. */
    @Test
    void recordToStringFormat() {
        assertEquals("Point[x=-1, y=0]", new Point(-1, 0).toString());
        assertEquals("Employee[name=Ann, salary=1]", new Employee("Ann", 1).toString());
    }

    /** equals compares every component. */
    @Test
    void recordEqualsUsesAllComponents() {
        assertNotEquals(new Employee("Ann", 1), new Employee("Ann", 2));
    }

    /** Java 14 (JEP 359): an explicit canonical constructor must be public (relaxed in Java 15). */
    @Test
    void canonicalConstructorMustBePublicInJava14() {
        String source = "public class Snippet { record R(int a) { R { } } }";
        assertFalse(InMemoryCompiler.errors("Snippet", source, PREVIEW).isEmpty());
    }

    /** Java 14 (JEP 305): a pattern variable is implicitly final (relaxed in Java 16). */
    @Test
    void patternVariableIsFinalInJava14() {
        String source = "public class Snippet { void f(Object o) { if (o instanceof String s) { s = \"x\"; } } }";
        assertFalse(InMemoryCompiler.errors("Snippet", source, PREVIEW).isEmpty());
    }

    /** The \<newline> escape joins lines: no newline in the value. */
    @Test
    void lineContinuationLeavesNoNewline() {
        assertFalse(TextBlocksSecondPreviewExample.longLine().contains("\n"));
    }
}
