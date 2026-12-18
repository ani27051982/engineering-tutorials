package regression;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.tutorials.jdbc.batch.BatchExample;
import com.tutorials.jdbc.callable.CallableExample;
import com.tutorials.jdbc.common.Databases;
import com.tutorials.jdbc.connections.ConnectionsExample;
import com.tutorials.jdbc.errors.ErrorHandlingExample;
import com.tutorials.jdbc.generatedkeys.GeneratedKeysExample;
import com.tutorials.jdbc.metadata.MetadataExample;
import com.tutorials.jdbc.pooling.PoolingExample;
import com.tutorials.jdbc.resultsets.ResultSetExample;
import com.tutorials.jdbc.statements.StatementsExample;
import com.tutorials.jdbc.transactions.TransactionsExample;
import java.io.PrintStream;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import support.Golden;

/**
 * Regression suite, part 3: every lesson's {@code main} (what {@code make run} and {@code make run-all}
 * start) prints exactly the walkthrough pinned in its golden file. {@code main} picks the database
 * from {@code -Ddb} / {@code DB}, so this runs only when that is H2 (the default), like the golden files.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class MainEntryPointsTest {

    static Stream<Arguments> mains() {
        return Stream.of(
                Arguments.of("connections", (Consumer<String[]>) ConnectionsExample::main),
                Arguments.of("statements", (Consumer<String[]>) StatementsExample::main),
                Arguments.of("resultsets", (Consumer<String[]>) ResultSetExample::main),
                Arguments.of("transactions", (Consumer<String[]>) TransactionsExample::main),
                Arguments.of("batch", (Consumer<String[]>) BatchExample::main),
                Arguments.of("generatedkeys", (Consumer<String[]>) GeneratedKeysExample::main),
                Arguments.of("callable", (Consumer<String[]>) CallableExample::main),
                Arguments.of("metadata", (Consumer<String[]>) MetadataExample::main),
                Arguments.of("pooling", (Consumer<String[]>) PoolingExample::main),
                Arguments.of("errors", (Consumer<String[]>) ErrorHandlingExample::main));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("mains")
    void mainPrintsTheGoldenWalkthrough(String golden, Consumer<String[]> main) {
        assumeTrue(Databases.current() == Databases.H2, "golden files are recorded on H2");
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
