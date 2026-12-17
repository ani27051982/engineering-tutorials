package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.JavaProcess;

/**
 * Integration checks that need a fresh JVM: command-line options whose behaviour Java 17 changed
 * (JEP 403, 410, 411) and the JVM-wide deserialization filter factory (JEP 415), which can be set
 * only once per JVM and therefore never inside the shared test JVM.
 *
 * <p>Each test starts {@code ${java.home}/bin/java} (the same JDK 17 that runs the tests) through
 * {@link JavaProcess}, which also passes {@code --enable-preview} when launching this module's own
 * classes, because the module is compiled with it.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class JvmFlagsIntegrationTest {

    private static final String FILTER_MAIN = "com.tutorials.java17.deserializationfilters.FilterFactoryMain";
    private static final String FACTORY = "com.tutorials.java17.deserializationfilters.RejectDateFilterFactory";

    /** JEP 403: --illegal-access is gone; the JVM starts but says it ignores the option. */
    @Test
    void illegalAccessOptionIsIgnoredWithAWarning() {
        JavaProcess.Result result = JavaProcess.run("--illegal-access=permit", "-version");
        assertEquals(0, result.exitCode, result.toString());
        assertTrue(result.output.contains("Ignoring option --illegal-access=permit"), result.output);
    }

    /** JEP 403: the supported escape hatch is --add-opens, which still works per package. */
    @Test
    void addOpensStillOpensAPackage() {
        JavaProcess.Result closed = JavaProcess.runMain("com.tutorials.java17.encapsulation.EncapsulationExample");
        assertTrue(closed.output.contains("setAccessible(true)     -> InaccessibleObjectException"), closed.output);
        JavaProcess.Result opened = JavaProcess.runMain("com.tutorials.java17.encapsulation.EncapsulationExample",
                "--add-opens", "java.base/java.lang=ALL-UNNAMED");
        assertEquals(0, opened.exitCode, opened.toString());
        assertTrue(opened.output.contains("java.base opens java.lang to us      = true"), opened.output);
        assertTrue(opened.output.contains("setAccessible(true)     -> accessible"), opened.output);
    }

    /** JEP 410: the experimental AOT compiler is removed, so its flag is now unknown. */
    @Test
    void useAotFlagIsUnrecognized() {
        JavaProcess.Result result = JavaProcess.run("-XX:+UseAOT", "-version");
        assertNotEquals(0, result.exitCode);
        assertTrue(result.output.contains("Unrecognized VM option 'UseAOT'"), result.output);
    }

    /** JEP 411: enabling the Security Manager still works in 17 but prints a deprecation warning. */
    @Test
    void securityManagerOnCommandLineWarns() {
        JavaProcess.Result result = JavaProcess.run("-Djava.security.manager", "-version");
        assertEquals(0, result.exitCode, result.toString());
        assertTrue(result.output.contains("The Security Manager is deprecated and will be removed"), result.output);
    }

    /** JEP 415: a JVM-wide filter factory named by a system property applies to every stream. */
    @Test
    void filterFactoryFromSystemProperty() {
        JavaProcess.Result result = JavaProcess.runMain(FILTER_MAIN, "-Djdk.serialFilterFactory=" + FACTORY);
        assertEquals(0, result.exitCode, result.toString());
        assertTrue(result.output.contains("factory: RejectDateFilterFactory"), result.output);
        assertTrue(result.output.contains("Note -> ok: Note"), result.output);
        assertTrue(result.output.contains("Date -> rejected"), result.output);
    }

    /** JEP 415: the factory can be set once by API; a second attempt is refused. */
    @Test
    void filterFactoryFromApiCanBeSetOnlyOnce() {
        JavaProcess.Result result = JavaProcess.runMain(FILTER_MAIN, new String[0], "api");
        assertEquals(0, result.exitCode, result.toString());
        assertTrue(result.output.contains("second setSerialFilterFactory: IllegalStateException"), result.output);
        assertTrue(result.output.contains("factory: RejectDateFilterFactory"), result.output);
        assertTrue(result.output.contains("Date -> rejected"), result.output);
    }

    /** Without a factory, the Java 9 style JVM-wide pattern filter (jdk.serialFilter) still works. */
    @Test
    void jdkSerialFilterPatternStillApplies() {
        JavaProcess.Result result = JavaProcess.runMain(FILTER_MAIN, "-Djdk.serialFilter=!java.util.Date");
        assertEquals(0, result.exitCode, result.toString());
        assertTrue(result.output.contains("Note -> ok: Note"), result.output);
        assertTrue(result.output.contains("Date -> rejected"), result.output);
    }
}
