package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.tutorials.java13.jvm.JavaProcess;
import com.tutorials.java13.jvm.JvmFeaturesExample;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Integration tests for Java 13's JVM-level features, with real child JVMs of the same JDK.
 *
 * <p>Nothing here can be shown with an API call: dynamic CDS (JEP 350), ZGC uncommit (JEP 351) and
 * the switchable socket implementation (JEP 353) are all chosen with command-line flags. So each
 * test starts {@code $JAVA_HOME/bin/java} through {@link JavaProcess} and checks what the child
 * printed. A dynamic archive builds on the JDK's default CDS archive, which is an optional part of
 * a JDK build, so that test uses a JUnit assumption (reported as skipped, never as passed, when
 * the archive is missing).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class JvmFeaturesIntegrationTest {

    /** The java-13 folder: surefire runs the tests with it as the working directory. */
    private static final Path MODULE_DIR = Path.of("").toAbsolutePath();

    /**
     * JEP 350 end to end: a training run writes the archive at exit, and the next run maps it and
     * loads the application class from it ("source: shared objects file").
     */
    @Test
    void dynamicArchiveIsWrittenAtExitAndUsedNextTime(@TempDir Path work) {
        assumeTrue(JvmFeaturesExample.baseArchivePresent(), "this JDK build ships no default CDS archive");
        Path jar = JvmFeaturesExample.buildSampleJar(MODULE_DIR, work);
        Path archive = work.resolve("app.jsa");

        // 1. Training run: the app runs normally and the archive appears when it exits.
        JavaProcess.Result training = JavaProcess.run(work, JvmFeaturesExample.archiveAtExitArgs(jar, archive));
        assertEquals(0, training.exitCode(), training.stderr());
        // While dumping, the JVM may log "[warning][cds] Skipping ..." lines to stdout (it cannot
        // archive lambda proxy classes on JDK 13), so compare only the program's own lines.
        assertEquals(List.of("DYNAMIC CDS ARCHIVE"), training.stdout().lines()
                .filter(line -> !line.startsWith("[")).collect(Collectors.toList()));
        assertTrue(Files.isRegularFile(archive), "archive written at exit");

        // 2. Production run: same output, and the class-load log names the shared archive.
        JavaProcess.Result production = JavaProcess.run(work, JvmFeaturesExample.useArchiveArgs(jar, archive));
        assertEquals(0, production.exitCode(), production.stderr());
        assertTrue(production.stdout().lines()
                        .anyMatch(line -> line.contains("CdsApp source: shared objects file")),
                "CdsApp came from the dynamic archive");
    }

    /** JEP 351: ZGC starts with an explicit uncommit delay, and the JVM reports the value it uses. */
    @Test
    void zgcAcceptsTheUncommitDelay(@TempDir Path work) {
        List<String> args = new ArrayList<>(JvmFeaturesExample.zgcUncommitFlags(7));
        args.add("-XX:+PrintFlagsFinal"); // prints every flag with its final value
        args.add("-version");
        JavaProcess.Result result = JavaProcess.run(work, args);
        assertEquals(0, result.exitCode(), result.stderr());
        assertTrue(result.stdout().lines().anyMatch(line -> line.contains(" ZUncommitDelay ") && line.contains("= 7 ")),
                "ZUncommitDelay is 7");
        assertTrue(result.stdout().lines().anyMatch(line -> line.contains(" UseZGC ") && line.contains("= true ")),
                "ZGC is the collector");
    }

    /**
     * JEP 353: the same socket program gives the same answer with the new implementation (the
     * default) and with the old one selected by the Java 13 escape hatch property. Later JDKs
     * ignore the property (the old code was removed), and the program still behaves the same.
     */
    @Test
    void socketProgramBehavesTheSameWithEitherImplementation(@TempDir Path work) {
        String classes = MODULE_DIR.resolve(Path.of("target", "classes")).toString();
        String main = "com.tutorials.java13.socket.LegacySocketExample";
        // target/classes also holds this module's preview classes, so the child JVM gets the same
        // --enable-preview flag as the test JVM (harmless for the non-preview class it runs).
        JavaProcess.Result newImpl = JavaProcess.run(work, "--enable-preview", "-cp", classes, main);
        JavaProcess.Result oldImpl = JavaProcess.run(work, "--enable-preview", "-Djdk.net.usePlainSocketImpl=true",
                "-cp", classes, main);
        assertEquals(0, newImpl.exitCode(), newImpl.stderr());
        assertEquals(0, oldImpl.exitCode(), oldImpl.stderr());
        assertTrue(newImpl.stdout().contains("echo replies: [HELLO, JAVA 13]"), newImpl.stdout());
        assertEquals(newImpl.stdout(), oldImpl.stdout());
    }
}
