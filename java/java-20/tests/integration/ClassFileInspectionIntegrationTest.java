package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.AccessFlag;
import java.lang.reflect.ClassFileFormatVersion;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Integration test for the Java 20 reflection additions: a real class ({@code
 * samples/class-inspection}) is compiled with javac for two releases, the class-file version is
 * read from the bytes and mapped with {@link ClassFileFormatVersion}, then the class is loaded
 * and its {@link AccessFlag}s are inspected, as a bytecode tool would do.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class ClassFileInspectionIntegrationTest {

    private static final Path SAMPLE = Path.of("samples", "class-inspection", "src", "inventory", "Item.java");

    /** Runs javac (ToolProvider) for one release and returns the output directory. */
    private static Path compile(Path out, int release) {
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        ByteArrayOutputStream errors = new ByteArrayOutputStream();
        int exit = javac.run(null, null, errors, "--release", Integer.toString(release),
                "-d", out.toString(), SAMPLE.toString());
        assertEquals(0, exit, errors.toString());
        return out;
    }

    /** Major version: bytes 6-7 of every class file (after the CAFEBABE magic and the minor version). */
    private static int majorVersion(Path classFile) throws Exception {
        byte[] bytes = Files.readAllBytes(classFile);
        assertEquals(0xCAFEBABE, ((bytes[0] & 0xFF) << 24) | ((bytes[1] & 0xFF) << 16) | ((bytes[2] & 0xFF) << 8) | (bytes[3] & 0xFF));
        return ((bytes[6] & 0xFF) << 8) | (bytes[7] & 0xFF);
    }

    private static Set<String> names(Set<AccessFlag> flags) {
        return flags.stream().map(AccessFlag::name).collect(Collectors.toCollection(TreeSet::new));
    }

    @Test
    void classFileVersionsAreMappedToReleases(@TempDir Path out8, @TempDir Path out20) throws Exception {
        int major8 = majorVersion(compile(out8, 8).resolve("inventory/Item.class"));
        int major20 = majorVersion(compile(out20, 20).resolve("inventory/Item.class"));
        assertEquals(ClassFileFormatVersion.RELEASE_8, ClassFileFormatVersion.fromMajor(major8));
        assertEquals(ClassFileFormatVersion.RELEASE_20, ClassFileFormatVersion.fromMajor(major20));
        assertTrue(ClassFileFormatVersion.latest().compareTo(ClassFileFormatVersion.RELEASE_20) >= 0,
                "the running JDK can read Java 20 class files");
    }

    @Test
    void loadedClassReportsItsFlags(@TempDir Path out) throws Exception {
        compile(out, 20);
        try (URLClassLoader loader = new URLClassLoader(new URL[] {out.toUri().toURL()}, null)) {
            Class<?> item = loader.loadClass("inventory.Item");
            // Top-level classes report their raw class-file flags. javac also sets ACC_SUPER on
            // every class it writes, so SUPER may appear next to the source-level flags.
            Set<String> classFlags = names(item.accessFlags());
            assertTrue(classFlags.containsAll(Set.of("ABSTRACT", "PUBLIC")), classFlags.toString());
            assertTrue(Set.of("ABSTRACT", "PUBLIC", "SUPER").containsAll(classFlags), classFlags.toString());
            assertEquals(Set.of("FINAL", "PUBLIC", "STATIC"), names(item.getField("CATEGORY").accessFlags()));
            assertEquals(Set.of("PROTECTED", "TRANSIENT"), names(item.getDeclaredField("cachedHash").accessFlags()));
            assertEquals(Set.of("ABSTRACT", "PUBLIC"), names(item.getMethod("priceInCents").accessFlags()));
            Class<?> itemArray = item.arrayType();
            assertEquals(Set.of("PUBLIC", "STATIC", "SYNCHRONIZED", "VARARGS"),
                    names(item.getMethod("total", itemArray).accessFlags()));
        }
    }
}
