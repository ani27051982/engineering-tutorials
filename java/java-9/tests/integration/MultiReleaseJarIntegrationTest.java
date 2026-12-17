package integration;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.jar.JarFile;
import java.util.spi.ToolProvider;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import support.Jdk;

/**
 * Integration scenario for multi-release JAR files (JEP 238): one jar carries a Java 8 version
 * of {@code com.mr.Version} at the root and a Java 9 version under
 * {@code META-INF/versions/9/}; a Java 9+ runtime picks the newer one automatically.
 *
 * <p>Steps: compile {@code samples/multirelease/base} with {@code --release 8} and
 * {@code samples/multirelease/java9} with {@code --release 9}, package them with the jar tool
 * (found in-process through {@link ToolProvider}, itself new in Java 9), run the jar, and open it
 * with {@code JarFile}'s versioned constructor to see which entry each release would load.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class MultiReleaseJarIntegrationTest {

    /** Builds the multi-release jar and returns its path. */
    private static Path buildJar(Path tmp) throws Exception {
        Path base = tmp.resolve("base");
        Path v9 = tmp.resolve("v9");
        compile(Paths.get("samples", "multirelease", "base"), base, "8", null);
        // The Java 9 Version class only needs base's classes on the class path to compile against.
        compile(Paths.get("samples", "multirelease", "java9"), v9, "9", base);
        Path jar = tmp.resolve("mr.jar");
        ToolProvider jarTool = ToolProvider.findFirst("jar").orElseThrow(IllegalStateException::new);
        ByteArrayOutputStream log = new ByteArrayOutputStream();
        PrintStream ps = new PrintStream(log, true, "UTF-8");
        int code = jarTool.run(ps, ps, "--create", "--file", jar.toString(), "--main-class", "com.mr.Main",
                "-C", base.toString(), ".", "--release", "9", "-C", v9.toString(), ".");
        assertEquals(0, code, new String(log.toByteArray(), StandardCharsets.UTF_8));
        return jar;
    }

    private static void compile(Path src, Path out, String release, Path classPath) throws Exception {
        List<String> args = new ArrayList<>(Arrays.asList("--release", release, "-d", out.toString()));
        if (classPath != null) {
            args.add("-cp");
            args.add(classPath.toString());
        }
        // javac warns that --release 8 is old on newer JDKs; -Xlint:-options keeps the log quiet.
        args.add("-Xlint:-options");
        args.addAll(Jdk.javaFiles(src));
        Jdk.Result r = Jdk.javac(args);
        assertEquals(0, r.exitCode, r.output);
    }

    @Test
    void java9RuntimeLoadsTheVersionedClass(@TempDir Path tmp) throws Exception {
        Path jar = buildJar(tmp);
        Jdk.Result run = Jdk.java("-jar", jar.toString());
        assertEquals(0, run.exitCode, run.output);
        assertEquals("Version says: Java 9+ implementation (ProcessHandle available: true)\n", run.output);
    }

    /** Reads one entry's bytes (InputStream.readAllBytes is new in Java 9). */
    private static byte[] bytes(ZipFile zip, ZipEntry entry) throws Exception {
        try (InputStream in = zip.getInputStream(entry)) {
            return in.readAllBytes();
        }
    }

    @Test
    void versionedJarFileViewPicksTheEntryPerRelease(@TempDir Path tmp) throws Exception {
        Path jar = buildJar(tmp);
        File file = jar.toFile();
        String name = "com/mr/Version.class";
        byte[] root;
        byte[] versioned;
        // A plain ZipFile ignores versioning: both physical entries are visible by their real names.
        try (ZipFile raw = new ZipFile(file)) {
            root = bytes(raw, raw.getEntry(name));
            versioned = bytes(raw, raw.getEntry("META-INF/versions/9/" + name));
        }
        assertFalse(Arrays.equals(root, versioned));
        // Opened "as Java 8": the logical name resolves to the root entry.
        try (JarFile as8 = new JarFile(file, true, ZipFile.OPEN_READ, Runtime.Version.parse("8"))) {
            assertTrue(as8.isMultiRelease());
            assertArrayEquals(root, bytes(as8, as8.getJarEntry(name)));
        }
        // Opened "as Java 9": the same logical name now resolves to META-INF/versions/9/...
        try (JarFile as9 = new JarFile(file, true, ZipFile.OPEN_READ, Runtime.Version.parse("9"))) {
            assertArrayEquals(versioned, bytes(as9, as9.getJarEntry(name)));
            assertEquals(9, as9.getVersion().major());
        }
    }
}
