package unit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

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
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Every lesson folder has exactly one runnable {@code main} that demonstrates it, and every such
 * {@code main} runs to completion and prints something.
 *
 * <p>The lessons are found by scanning the source tree (Surefire runs with this folder as the
 * working directory): a lesson folder is {@code datastructures/<topic>} or
 * {@code algorithms/<category>/<algorithm>}, except the support code in
 * {@code algorithms/graphutil}. A new lesson without a {@code main}, or a folder with two, makes
 * the count check fail.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class LessonMainsTest {

    private static final Pattern MAIN = Pattern.compile("public\\s+static\\s+void\\s+main\\s*\\(\\s*String\\s*\\[\\]\\s*\\w+\\s*\\)");
    private static final Pattern PACKAGE = Pattern.compile("^package\\s+([\\w.]+)\\s*;", Pattern.MULTILINE);

    /** Lesson folders, relative to this folder, with {@code /} separators. */
    private static Set<String> lessonFolders() throws IOException {
        Set<String> folders = new TreeSet<>();
        try (Stream<Path> topics = Files.list(Path.of("datastructures"))) {
            topics.filter(Files::isDirectory).forEach(p -> folders.add(slashes(p)));
        }
        try (Stream<Path> categories = Files.list(Path.of("algorithms"))) {
            for (Path category : categories.filter(Files::isDirectory).toList()) {
                if (category.getFileName().toString().equals("graphutil")) {
                    continue; // support code for the graph lessons, not a lesson
                }
                try (Stream<Path> algorithms = Files.list(category)) {
                    algorithms.filter(Files::isDirectory).forEach(p -> folders.add(slashes(p)));
                }
            }
        }
        return folders;
    }

    /** Fully qualified class name -> its folder, for every lesson source file with a main. */
    private static Map<String, String> mainClasses() throws IOException {
        Map<String, String> mains = new TreeMap<>();
        for (String root : List.of("datastructures", "algorithms")) {
            List<Path> sources;
            try (Stream<Path> walk = Files.walk(Path.of(root))) {
                sources = walk.filter(p -> p.toString().endsWith(".java")).toList();
            }
            for (Path source : sources) {
                String text = read(source);
                if (!MAIN.matcher(text).find()) {
                    continue;
                }
                Matcher pkg = PACKAGE.matcher(text);
                assertTrue(pkg.find(), source + " has no package declaration");
                String simpleName = source.getFileName().toString().replaceFirst("\\.java$", "");
                mains.put(pkg.group(1) + "." + simpleName, slashes(source.getParent()));
            }
        }
        return mains;
    }

    @Test
    @DisplayName("every lesson folder has exactly one class with a main")
    void oneMainPerLessonFolder() throws IOException {
        Set<String> lessons = lessonFolders();
        Map<String, String> mains = mainClasses();
        assertFalse(lessons.isEmpty(), "no lesson folders found; is the working directory dsa/java?");
        assertEquals(lessons, new TreeSet<>(mains.values()), "lesson folders with a main must be exactly the lesson folders");
        assertEquals(lessons.size(), mains.size(), "a lesson folder has more than one main: " + mains);
    }

    @TestFactory
    @DisplayName("every lesson main runs and prints its demo")
    List<DynamicTest> everyMainRunsAndPrints() throws IOException {
        List<DynamicTest> tests = new ArrayList<>();
        for (String className : mainClasses().keySet()) {
            tests.add(DynamicTest.dynamicTest(className, () -> {
                String output = runMain(className);
                assertFalse(output.isBlank(), className + ".main printed nothing");
            }));
        }
        return tests;
    }

    /** Invokes {@code className.main(new String[0])} with System.out captured. */
    private static String runMain(String className) throws ReflectiveOperationException {
        Method main = Class.forName(className).getMethod("main", String[].class);
        assertTrue(Modifier.isStatic(main.getModifiers()), className + ".main is not static");
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        PrintStream original = System.out;
        System.setOut(new PrintStream(buffer, true, StandardCharsets.UTF_8));
        try {
            main.invoke(null, (Object) new String[0]);
        } catch (InvocationTargetException e) {
            fail(className + ".main threw " + e.getCause(), e.getCause());
        } finally {
            System.setOut(original);
        }
        return buffer.toString(StandardCharsets.UTF_8);
    }

    private static String read(Path source) {
        try {
            return Files.readString(source);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String slashes(Path p) {
        return p.toString().replace('\\', '/');
    }
}
