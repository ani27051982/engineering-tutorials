package regression;

import com.tutorials.java22.coreapis.CoreApisExample;
import com.tutorials.java22.ffm.ForeignFunctionMemoryExample;
import com.tutorials.java22.listformat.ListFormatExample;
import com.tutorials.java22.multifilelaunch.MultiFileLaunchExample;
import com.tutorials.java22.unnamedvariables.UnnamedVariablesExample;
import com.tutorials.java22.vectorapi.VectorApiExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;

/**
 * Regression suite, part 1: every standard (and incubator) demo's printed walkthrough must match
 * its golden file under {@code tests/regression/golden}, so any change in behaviour shows up as a
 * readable diff. The preview demos are checked by {@link PreviewGoldenOutputTest}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class GoldenOutputTest {

    /** Unnamed variables and patterns demo (standard in 22). */
    @Test
    void unnamedVariables() {
        Golden.assertMatches("unnamed-variables", Golden.capture(UnnamedVariablesExample::demo));
    }

    /** FFM demo: downcalls, upcalls, layouts (standard in 22). */
    @Test
    void foreignFunctionMemory() {
        Golden.assertMatches("foreign-function-memory", Golden.capture(ForeignFunctionMemoryExample::demo));
    }

    /** Multi-file source launch demo: commands and source roots. */
    @Test
    void multiFileLaunch() {
        Golden.assertMatches("multi-file-launch", Golden.capture(MultiFileLaunchExample::demo));
    }

    /** java.text.ListFormat demo in several locales. */
    @Test
    void listFormat() {
        Golden.assertMatches("list-format", Golden.capture(ListFormatExample::demo));
    }

    /** Smaller API additions of 22. */
    @Test
    void coreApis() {
        Golden.assertMatches("core-apis", Golden.capture(CoreApisExample::demo));
    }

    /** Vector API demo (seventh incubator). */
    @Test
    void vectorApi() {
        Golden.assertMatches("vector-api", Golden.capture(VectorApiExample::demo));
    }
}
