package regression;

import com.tutorials.java10.apiadditions.ManagementAndLockAdditionsExample;
import com.tutorials.java10.io.CharsetIoAdditionsExample;
import com.tutorials.java10.jvm.ContainerAwarenessExample;
import com.tutorials.java10.localeextensions.UnicodeLocaleExtensionsExample;
import com.tutorials.java10.localvariabletypeinference.VarExample;
import com.tutorials.java10.localvariabletypeinference.VarNonDenotableTypesExample;
import com.tutorials.java10.optional.OptionalOrElseThrowExample;
import com.tutorials.java10.unmodifiablecopies.UnmodifiableCopiesExample;
import com.tutorials.java10.versioning.TimeBasedVersionExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;

/**
 * Regression suite, part 1: every demo's printed walkthrough must match its golden file in
 * tests/regression/golden, so a change in behaviour (ours or the JDK's) shows up as a readable diff.
 *
 * <p>The demos avoid clocks, pids, machine sizes and hash order, so the files are stable across
 * runs. They were generated on JDK 11 with {@code --release 10}; nothing they print differs
 * between JDK 10 and 11 (for example the version demo parses fixed strings instead of printing
 * the running JDK's version). Regenerate with {@code make golden} after an intended change and review the diff.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class GoldenOutputTest {

    @Test
    void managementAndLockAdditions() {
        Golden.assertMatches("management-and-lock-additions", Golden.capture(ManagementAndLockAdditionsExample::demo));
    }

    @Test
    void charsetIoAdditions() {
        Golden.assertMatches("charset-io-additions", Golden.capture(CharsetIoAdditionsExample::demo));
    }

    @Test
    void containerAwareness() {
        Golden.assertMatches("container-awareness", Golden.capture(ContainerAwarenessExample::demo));
    }

    @Test
    void unicodeLocaleExtensions() {
        Golden.assertMatches("unicode-locale-extensions", Golden.capture(UnicodeLocaleExtensionsExample::demo));
    }

    @Test
    void var() {
        Golden.assertMatches("var", Golden.capture(VarExample::demo));
    }

    @Test
    void varNonDenotableTypes() {
        Golden.assertMatches("var-non-denotable-types", Golden.capture(VarNonDenotableTypesExample::demo));
    }

    @Test
    void optionalOrElseThrow() {
        Golden.assertMatches("optional-or-else-throw", Golden.capture(OptionalOrElseThrowExample::demo));
    }

    @Test
    void unmodifiableCopies() {
        Golden.assertMatches("unmodifiable-copies", Golden.capture(UnmodifiableCopiesExample::demo));
    }

    @Test
    void timeBasedVersion() {
        Golden.assertMatches("time-based-version", Golden.capture(TimeBasedVersionExample::demo));
    }
}
