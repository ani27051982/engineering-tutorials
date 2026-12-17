package regression;

import com.tutorials.java22.preview.classfile.ClassFileExample;
import com.tutorials.java22.preview.gatherers.GatherersExample;
import com.tutorials.java22.preview.implicitclasses.ImplicitClassesExample;
import com.tutorials.java22.preview.scopedvalues.ScopedValuesExample;
import com.tutorials.java22.preview.statementsbeforesuper.StatementsBeforeSuperExample;
import com.tutorials.java22.preview.stringtemplates.StringTemplatesExample;
import com.tutorials.java22.preview.structuredconcurrency.StructuredConcurrencyExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;

/**
 * Regression suite, part 1b: the golden output of the PREVIEW demos (statements before super,
 * gatherers, class-file API, string templates, structured concurrency, scoped values, implicit
 * classes). Kept separate because preview code only compiles and runs on exactly JDK 22 with
 * {@code --enable-preview}; these golden files were written by hand from the Java 22 API docs and
 * cross-checked on neighbouring JDKs where the API is identical.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class PreviewGoldenOutputTest {

    /** Statements before super(...) demo (JEP 447). */
    @Test
    void statementsBeforeSuper() {
        Golden.assertMatches("statements-before-super", Golden.capture(StatementsBeforeSuperExample::demo));
    }

    /** Stream gatherers demo (JEP 461). */
    @Test
    void gatherers() {
        Golden.assertMatches("gatherers", Golden.capture(GatherersExample::demo));
    }

    /** Class-File API demo (JEP 457). */
    @Test
    void classFile() {
        Golden.assertMatches("class-file", Golden.capture(ClassFileExample::demo));
    }

    /** String templates demo (JEP 459, second preview). */
    @Test
    void stringTemplates() {
        Golden.assertMatches("string-templates", Golden.capture(StringTemplatesExample::demo));
    }

    /** Structured concurrency demo (JEP 462). */
    @Test
    void structuredConcurrency() {
        Golden.assertMatches("structured-concurrency", Golden.capture(StructuredConcurrencyExample::demo));
    }

    /** Scoped values demo (JEP 464). */
    @Test
    void scopedValues() {
        Golden.assertMatches("scoped-values", Golden.capture(ScopedValuesExample::demo));
    }

    /** Implicit classes demo (JEP 463). */
    @Test
    void implicitClasses() {
        Golden.assertMatches("implicit-classes", Golden.capture(ImplicitClassesExample::demo));
    }
}
