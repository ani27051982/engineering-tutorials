package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Integration scenario for the JVM-only change of Java 8 (JEP 122, PermGen removed): launch a
 * child JVM of the same installation (java.home) with old and new flags and look at what it says.
 *
 * <p>No API exists for this change, so the honest check is the JVM's own behaviour: the old
 * {@code -XX:PermSize} flag is accepted but ignored with a warning, and the new
 * {@code -XX:MaxMetaspaceSize} limits the Metaspace pool that the MetaspaceExample lesson reports.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class JvmFlagsIntegrationTest {

    /** Runs java.home/bin/java with the given arguments; returns exit code and merged output. */
    private static String[] runJava(String... args) throws IOException, InterruptedException {
        List<String> cmd = new ArrayList<>();
        cmd.add(System.getProperty("java.home") + File.separator + "bin" + File.separator + "java");
        cmd.addAll(Arrays.asList(args));
        ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
        pb.environment().remove("JAVA_TOOL_OPTIONS"); // keep the child's output free of "Picked up..."
        Process p = pb.start();
        String out = readAll(p.getInputStream());
        assertTrue(p.waitFor(60, TimeUnit.SECONDS), "child JVM timed out");
        return new String[] {String.valueOf(p.exitValue()), out};
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        byte[] chunk = new byte[4096];
        int n;
        while ((n = in.read(chunk)) > 0) {
            buf.write(chunk, 0, n);
        }
        return new String(buf.toByteArray(), StandardCharsets.UTF_8);
    }

    @Test
    void permSizeFlagIsIgnoredWithWarning() throws Exception {
        String[] r = runJava("-XX:PermSize=64m", "-version");
        assertEquals("0", r[0]);
        assertTrue(r[1].contains("support was removed in 8.0"), r[1]);
    }

    @Test
    void maxMetaspaceSizeIsAcceptedAndMetaspacePoolExists() throws Exception {
        String[] r = runJava("-XX:MaxMetaspaceSize=128m", "-cp", "target/classes",
                "com.tutorials.java8.jvm.MetaspaceExample");
        assertEquals("0", r[0], r[1]);
        assertTrue(r[1].contains("Metaspace pool present: true"), r[1]);
        assertTrue(r[1].contains("PermGen pool present: false"), r[1]);
    }
}
