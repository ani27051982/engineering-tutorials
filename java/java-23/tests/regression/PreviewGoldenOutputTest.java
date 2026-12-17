package regression;

import com.tutorials.java23.preview.classfile.ClassFileExample;
import com.tutorials.java23.preview.flexibleconstructors.FlexibleConstructorsExample;
import com.tutorials.java23.preview.gatherers.GatherersExample;
import com.tutorials.java23.preview.implicitclasses.ImplicitClassesExample;
import com.tutorials.java23.preview.moduleimports.ModuleImportsExample;
import com.tutorials.java23.preview.primitivepatterns.PrimitivePatternsExample;
import com.tutorials.java23.preview.scopedvalues.ScopedValuesExample;
import com.tutorials.java23.preview.structuredconcurrency.StructuredConcurrencyExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;

/**
 * Regression suite, part 1b: the golden output of the PREVIEW demos. Kept separate because preview
 * code only compiles and runs on exactly JDK 23 with {@code --enable-preview}. These golden files
 * were produced by running the same code on neighbouring JDKs where the feature behaves the same
 * (JDK 25 for primitive patterns, module imports, gatherers, flexible constructors and the
 * class-file API; JDK 21 for structured concurrency; JDK 25 for scoped values with the forking
 * part adapted), then checked by hand against the Java 23 API docs.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class PreviewGoldenOutputTest {

    /** JEP 455: exact conversions and primitive switches. */
    @Test
    void primitivePatterns() {
        Golden.assertMatches("primitive-patterns", Golden.capture(PrimitivePatternsExample::demo));
    }

    /** JEP 476: names resolved through module imports. */
    @Test
    void moduleImports() {
        Golden.assertMatches("module-imports", Golden.capture(ModuleImportsExample::demo));
    }

    /** JEP 473: built-in and custom gatherers. */
    @Test
    void gatherers() {
        Golden.assertMatches("gatherers", Golden.capture(GatherersExample::demo));
    }

    /** JEP 466: generate, verify, transform, load. */
    @Test
    void classFile() {
        Golden.assertMatches("class-file", Golden.capture(ClassFileExample::demo));
    }

    /** JEP 482: prologue validation and early field assignment. */
    @Test
    void flexibleConstructors() {
        Golden.assertMatches("flexible-constructors", Golden.capture(FlexibleConstructorsExample::demo));
    }

    /** JEP 477: launch command and implicit imports. */
    @Test
    void implicitClasses() {
        Golden.assertMatches("implicit-classes", Golden.capture(ImplicitClassesExample::demo));
    }

    /** JEP 480: both policies plus the custom scope. */
    @Test
    void structuredConcurrency() {
        Golden.assertMatches("structured-concurrency", Golden.capture(StructuredConcurrencyExample::demo));
    }

    /** JEP 481: binding, rebinding, exception transparency, inheritance. */
    @Test
    void scopedValues() {
        Golden.assertMatches("scoped-values", Golden.capture(ScopedValuesExample::demo));
    }
}
