package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java18.smallapis.SmallApiAdditions;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.CompletionException;
import javax.lang.model.SourceVersion;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link SmallApiAdditions}: Duration.isPositive, Subject.callAs/current,
 * SourceVersion and Runtime.Version, and the disallowed Security Manager.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SmallApiAdditionsTest {

    @Test
    void isPositiveIsStrict() {
        assertTrue(SmallApiAdditions.isPositive(Duration.ofNanos(1)));
        assertFalse(SmallApiAdditions.isPositive(Duration.ZERO));
        assertFalse(SmallApiAdditions.isPositive(Duration.ofDays(-1)));
    }

    @Test
    void callAsMakesTheSubjectCurrent() throws Exception {
        assertEquals("grace", SmallApiAdditions.runAs("grace", SmallApiAdditions::currentUser));
    }

    @Test
    void noSubjectOutsideCallAs() {
        assertEquals("(no subject)", SmallApiAdditions.currentUser());
    }

    @Test
    void callAsWrapsCheckedExceptionsInCompletionException() {
        CompletionException e = assertThrows(CompletionException.class,
                () -> SmallApiAdditions.runAs("x", () -> {
                    throw new IOException("disk");
                }));
        assertInstanceOf(IOException.class, e.getCause());
    }

    @Test
    void sourceVersionMapsToAndFromRuntimeVersion() {
        assertEquals(SourceVersion.RELEASE_18, SmallApiAdditions.sourceVersionOf("18"));
        assertEquals(SourceVersion.RELEASE_11, SmallApiAdditions.sourceVersionOf("11.0.2"));
        assertEquals(Runtime.Version.parse("17"), SourceVersion.RELEASE_17.runtimeVersion());
    }

    @Test
    void securityManagerIsDisallowedByDefault() {
        assertEquals("UnsupportedOperationException", SmallApiAdditions.trySetSecurityManager());
    }
}
