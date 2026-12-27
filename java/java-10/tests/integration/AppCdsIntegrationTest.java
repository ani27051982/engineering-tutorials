package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.spi.ToolProvider;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import support.Jdk;

/**
 * Application Class-Data Sharing (AppCDS, JEP 310, JVM / tooling in Java 10), done for real in
 * the three classic steps:
 *
 * <ol>
 *   <li>run the app once and record the classes it loads ({@code -XX:DumpLoadedClassList});</li>
 *   <li>dump those classes, JDK and application ones, into a shared archive
 *       ({@code -Xshare:dump -XX:SharedClassListFile -XX:SharedArchiveFile});</li>
 *   <li>start the app with the archive and check that the application class came from
 *       "shared objects file" instead of being parsed from the jar.</li>
 * </ol>
 *
 * <p>Java 10 opened CDS to application classes (it was JDK-classes-only, or a commercial feature).
 * On JDK 10 the {@code -XX:+UseAppCDS} flag is still required; JDK 11 made it the default and
 * ignores the flag with a warning, so the test adds it only on 10. CDS archives only classes from jar files,
 * which is why the test packs {@code target/classes} into a jar first.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class AppCdsIntegrationTest {

    private static final String MAIN = "com.tutorials.java10.optional.OptionalOrElseThrowExample";

    /** JVM options shared by all three steps. */
    private static List<String> base(Path jar) {
        List<String> args = new ArrayList<>();
        if (Runtime.version().feature() == 10) {
            args.add("-XX:+UseAppCDS"); // needed on 10, obsolete (warning) from 11
        }
        args.add("-cp");
        args.add(jar.toString());
        return args;
    }

    private static Jdk.Result java(List<String> args) throws Exception {
        return Jdk.java(args.toArray(new String[0]));
    }

    @Test
    void applicationClassIsLoadedFromTheSharedArchive(@TempDir Path tmp) throws Exception {
        Path jar = tmp.resolve("app.jar");
        ToolProvider jarTool = ToolProvider.findFirst("jar").orElseThrow();
        ByteArrayOutputStream log = new ByteArrayOutputStream();
        PrintStream ps = new PrintStream(log, true, StandardCharsets.UTF_8); // Java 10 constructor
        assertEquals(0, jarTool.run(ps, ps, "--create", "--file", jar.toString(), "-C", "target/classes", "."),
                log.toString(StandardCharsets.UTF_8));

        Path classList = tmp.resolve("classes.lst");
        Path archive = tmp.resolve("app.jsa");

        List<String> record = base(jar);
        record.addAll(0, Arrays.asList("-Xshare:off", "-XX:DumpLoadedClassList=" + classList));
        record.add(MAIN);
        Jdk.Result r1 = java(record);
        assertEquals(0, r1.exitCode, r1.output);

        List<String> dump = base(jar);
        dump.addAll(0, Arrays.asList("-Xshare:dump", "-XX:SharedClassListFile=" + classList,
                "-XX:SharedArchiveFile=" + archive));
        Jdk.Result r2 = java(dump);
        assertEquals(0, r2.exitCode, r2.output);

        List<String> use = base(jar);
        use.addAll(0, Arrays.asList("-Xshare:on", "-XX:SharedArchiveFile=" + archive, "-Xlog:class+load=info"));
        use.add(MAIN);
        Jdk.Result r3 = java(use);
        assertEquals(0, r3.exitCode, r3.output);
        assertTrue(r3.output.contains(MAIN + " source: shared objects file"), r3.output);
        assertTrue(r3.output.contains("id 1 -> ada"), "the program itself still runs normally");
    }
}
