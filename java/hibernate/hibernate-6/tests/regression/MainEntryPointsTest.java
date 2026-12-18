package regression;

import com.tutorials.hibernate6.batching.BatchingLesson;
import com.tutorials.hibernate6.bootstrapping.BootstrappingLesson;
import com.tutorials.hibernate6.caching.CachingLesson;
import com.tutorials.hibernate6.criteria.CriteriaLesson;
import com.tutorials.hibernate6.fetching.FetchingLesson;
import com.tutorials.hibernate6.hql.HqlLesson;
import com.tutorials.hibernate6.lifecycle.LifecycleLesson;
import com.tutorials.hibernate6.locking.LockingLesson;
import com.tutorials.hibernate6.mapping.MappingLesson;
import com.tutorials.hibernate6.nativequery.NativeQueryLesson;
import com.tutorials.hibernate6.relationships.RelationshipsLesson;
import java.io.PrintStream;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import support.Databases;
import support.Golden;

/**
 * Regression suite, part 3: every lesson's {@code main} (what {@code make run} and
 * {@code make run-all} start) prints exactly the walkthrough pinned in its golden file. Like the
 * golden files, this runs only on H2.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class MainEntryPointsTest {

    @BeforeAll
    static void onlyOnH2() {
        Databases.assumeH2();
    }

    static Stream<Arguments> mains() {
        return Stream.of(
                Arguments.of("01-bootstrapping", (Consumer<String[]>) BootstrappingLesson::main),
                Arguments.of("02-mapping", (Consumer<String[]>) MappingLesson::main),
                Arguments.of("03-relationships", (Consumer<String[]>) RelationshipsLesson::main),
                Arguments.of("04-fetching", (Consumer<String[]>) FetchingLesson::main),
                Arguments.of("05-lifecycle", (Consumer<String[]>) LifecycleLesson::main),
                Arguments.of("06-hql", (Consumer<String[]>) HqlLesson::main),
                Arguments.of("07-criteria", (Consumer<String[]>) CriteriaLesson::main),
                Arguments.of("08-native-queries", (Consumer<String[]>) NativeQueryLesson::main),
                Arguments.of("09-caching", (Consumer<String[]>) CachingLesson::main),
                Arguments.of("10-locking", (Consumer<String[]>) LockingLesson::main),
                Arguments.of("11-batching", (Consumer<String[]>) BatchingLesson::main));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("mains")
    void mainPrintsTheGoldenWalkthrough(String golden, Consumer<String[]> main) {
        Golden.assertMatches(golden, Golden.capture(out -> runWithStdout(out, main)));
    }

    /** Runs {@code main} with {@code System.out} pointing at {@code out}, then puts the console back. */
    private static void runWithStdout(PrintStream out, Consumer<String[]> main) {
        PrintStream console = System.out;
        System.setOut(out);
        try {
            main.accept(new String[0]);
        } finally {
            System.setOut(console);
        }
    }
}
