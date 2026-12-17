package regression;

import com.tutorials.java18.corereflection.MethodHandleReflection;
import com.tutorials.java18.finalization.CleanerInsteadOfFinalize;
import com.tutorials.java18.inetaddressresolver.ResolverExample;
import com.tutorials.java18.javadocsnippets.JavadocSnippets;
import com.tutorials.java18.mathdivision.CeilingDivision;
import com.tutorials.java18.propertiesstore.ReproducibleProperties;
import com.tutorials.java18.simplewebserver.SimpleWebServerExample;
import com.tutorials.java18.smallapis.SmallApiAdditions;
import com.tutorials.java18.utf8default.Utf8ByDefault;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;

/**
 * Regression suite, part 1: every standard demo's printed walkthrough must match its golden
 * file, so a change in behaviour (ours or the JDK's) shows up as a readable diff. The preview
 * demo has its own golden test in {@code regression.preview}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class GoldenOutputTest {

    @Test
    void utf8Default() {
        Golden.assertMatches("utf8default", Golden.capture(Utf8ByDefault::demo));
    }

    @Test
    void simpleWebServer() {
        Golden.assertMatches("simplewebserver", Golden.capture(SimpleWebServerExample::demo));
    }

    @Test
    void javadocSnippets() {
        Golden.assertMatches("javadocsnippets", Golden.capture(JavadocSnippets::demo));
    }

    @Test
    void coreReflection() {
        Golden.assertMatches("corereflection", Golden.capture(MethodHandleReflection::demo));
    }

    @Test
    void inetAddressResolver() {
        Golden.assertMatches("inetaddressresolver", Golden.capture(ResolverExample::demo));
    }

    @Test
    void finalization() {
        Golden.assertMatches("finalization", Golden.capture(CleanerInsteadOfFinalize::demo));
    }

    @Test
    void mathDivision() {
        Golden.assertMatches("mathdivision", Golden.capture(CeilingDivision::demo));
    }

    @Test
    void propertiesStore() {
        Golden.assertMatches("propertiesstore", Golden.capture(ReproducibleProperties::demo));
    }

    @Test
    void smallApis() {
        Golden.assertMatches("smallapis", Golden.capture(SmallApiAdditions::demo));
    }
}
