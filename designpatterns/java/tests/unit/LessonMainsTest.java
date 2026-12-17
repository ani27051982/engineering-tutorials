package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/**
 * Every lesson folder has exactly one runnable {@code main}, and every one of them runs.
 *
 * <p>The source tree is scanned (not a hand-kept list), so a new lesson without a main, or a main
 * that throws, fails this test. Each main is invoked reflectively with {@code System.out}
 * captured; it must return normally and print something.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class LessonMainsTest {

    /** The four lesson areas; every direct sub-folder with a README.md is one lesson. */
    private static final List<String> AREAS = List.of("creational", "structural", "behavioral", "microservices");

    private static final Pattern PACKAGE = Pattern.compile("^package\\s+([\\w.]+)\\s*;", Pattern.MULTILINE);

    private static final String MAIN_SIGNATURE = "public static void main(String[] args)";

    /** Surefire runs with the project folder as working directory (see pom.xml). */
    private static final Path ROOT = Path.of("").toAbsolutePath();

    /** Lesson folder (for example {@code creational/builder}) to the main classes found in it. */
    private static Map<String, List<String>> mainsByLesson() {
        Map<String, List<String>> result = new TreeMap<>();
        for (String area : AREAS) {
            try (Stream<Path> files = Files.walk(ROOT.resolve(area))) {
                files.filter(p -> p.toString().endsWith(".java")).sorted().forEach(file -> {
                    String source = read(file);
                    if (!source.contains(MAIN_SIGNATURE)) {
                        return;
                    }
                    Matcher m = PACKAGE.matcher(source);
                    String pkg = m.find() ? m.group(1) + "." : "";
                    String className = pkg + file.getFileName().toString().replace(".java", "");
                    String lesson = ROOT.relativize(file.getParent()).toString().replace('\\', '/');
                    result.computeIfAbsent(lesson, k -> new ArrayList<>()).add(className);
                });
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return result;
    }

    private static TreeSet<String> lessonFolders() {
        TreeSet<String> lessons = new TreeSet<>();
        for (String area : AREAS) {
            try (Stream<Path> dirs = Files.list(ROOT.resolve(area))) {
                dirs.filter(Files::isDirectory)
                        .filter(d -> Files.exists(d.resolve("README.md")))
                        .forEach(d -> lessons.add(area + "/" + d.getFileName()));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return lessons;
    }

    private static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    void everyLessonFolderHasExactlyOneMain() {
        TreeSet<String> lessons = lessonFolders();
        Map<String, List<String>> mains = mainsByLesson();
        assertFalse(lessons.isEmpty(), "no lesson folders found under " + ROOT);
        TreeSet<String> missing = new TreeSet<>(lessons);
        missing.removeAll(mains.keySet());
        assertTrue(missing.isEmpty(), "lesson folders without a main: " + missing);
        TreeSet<String> stray = new TreeSet<>(mains.keySet());
        stray.removeAll(lessons);
        assertTrue(stray.isEmpty(), "mains outside a lesson folder: " + stray);
        mains.forEach((lesson, classes) -> assertEquals(1, classes.size(), lesson + " has several mains: " + classes));
        int mainCount = mains.values().stream().mapToInt(List::size).sum();
        assertEquals(lessons.size(), mainCount, "one main per lesson folder");
    }

    @TestFactory
    Stream<DynamicTest> everyMainRunsAndPrints() {
        return mainsByLesson().values().stream().flatMap(List::stream)
                .map(className -> DynamicTest.dynamicTest(className, () -> {
                    String output = runMain(className);
                    assertFalse(output.isBlank(), className + " printed nothing");
                    assertTrue(output.startsWith("== "), className + " should start with a '== ... ==' heading");
                }));
    }

    /** Invokes {@code className.main(new String[0])} and returns what it printed. */
    private static String runMain(String className) throws Exception {
        Method main = Class.forName(className).getMethod("main", String[].class);
        assertTrue(Modifier.isStatic(main.getModifiers()), className + ".main must be static");
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        PrintStream original = System.out;
        System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
        try {
            main.invoke(null, (Object) new String[0]);
        } catch (InvocationTargetException e) {
            // Surface the demo's own exception, not the reflection wrapper.
            throw e.getCause() instanceof Exception cause ? cause : e;
        } finally {
            System.setOut(original);
        }
        return captured.toString(StandardCharsets.UTF_8);
    }
}
