package regression;

import com.tutorials.java23.coreapis.CoreApisExample;
import com.tutorials.java23.generationalzgcdefault.GenerationalZgcDefaultExample;
import com.tutorials.java23.markdowndoc.MarkdownDocExample;
import com.tutorials.java23.unsafedeprecation.UnsafeDeprecationExample;
import com.tutorials.java23.vectorapi.VectorApiExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;

/**
 * Regression suite, part 1: every standard (non-preview) demo's printed walkthrough must match its
 * golden file in {@code tests/regression/golden}, so a change in behaviour (ours or the JDK's)
 * shows up as a readable diff. Preview demos are in {@link PreviewGoldenOutputTest}.
 *
 * <p>Regenerate with {@code make golden} and review the diff before committing.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class GoldenOutputTest {

    /** Instant.until, strict NumberFormat, random algorithms in java.base. */
    @Test
    void coreApis() {
        Golden.assertMatches("core-apis", Golden.capture(CoreApisExample::demo));
    }

    /** The ZGC flag table and the collector classification. */
    @Test
    void generationalZgcDefault() {
        Golden.assertMatches("generational-zgc-default", Golden.capture(GenerationalZgcDefaultExample::demo));
    }

    /** The Markdown comment sample and the javadoc command line. */
    @Test
    void markdownDoc() {
        Golden.assertMatches("markdown-doc", Golden.capture(MarkdownDocExample::demo));
    }

    /** Deprecation markers and the VarHandle / FFM replacements. */
    @Test
    void unsafeDeprecation() {
        Golden.assertMatches("unsafe-deprecation", Golden.capture(UnsafeDeprecationExample::demo));
    }

    /** Vector sums: identical on every CPU, whatever its lane count. */
    @Test
    void vectorApi() {
        Golden.assertMatches("vector-api", Golden.capture(VectorApiExample::demo));
    }
}
