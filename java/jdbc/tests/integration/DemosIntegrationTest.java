package integration;

import static org.junit.jupiter.api.Assertions.assertTrue;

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
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;

/**
 * Integration: every lesson's demo runs end to end on the selected database and prints the
 * lines that must hold everywhere (the exact output differs per database; the H2 output is
 * pinned by the regression suite).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@Tag("database")
class DemosIntegrationTest {

    private static final Databases DB = Databases.current();

    private static void assertContains(String output, String... expected) {
        for (String line : expected) {
            assertTrue(output.contains(line), "missing \"" + line + "\" in:\n" + output);
        }
    }

    /** Lesson 1. */
    @Test
    void connections() {
        assertContains(Golden.capture(out -> ConnectionsExample.demo(out, DB)),
                ": 4 books", "closing order: closed ResultSet, closed PreparedStatement, closed Connection");
    }

    /** Lesson 2. */
    @Test
    void statements() {
        assertContains(Golden.capture(out -> StatementsExample.demo(out, DB)),
                "Statement         -> 4 rows (every book leaked)", "PreparedStatement -> 0 rows", "[Don't Make Me Think]");
    }

    /** Lesson 3. */
    @Test
    void resultSets() {
        assertContains(Golden.capture(out -> ResultSetExample.demo(out, DB)),
                "Untitled Draft: NULL (getDouble returned 0.0)", "price of Clean Code now 29.99", "read 5 rows");
    }

    /** Lesson 4. */
    @Test
    void transactions() {
        assertContains(Golden.capture(out -> TransactionsExample.demo(out, DB)),
                "moved 3 in one transaction -> Effective Java 7, Refactoring 3",
                "rolled back -> Effective Java 7, Refactoring 3", "(2 copies lost)", "5 books, last: Domain-Driven Design");
    }

    /** Lesson 5. */
    @Test
    void batch() {
        assertContains(Golden.capture(out -> BatchExample.demo(out, DB)),
                "1000 rows, executeBatch every 250 rows, one commit -> 1000 rows:", "books now: 1004", "3 ids, consecutive: true", "books now: 10");
    }

    /** Lesson 6. */
    @Test
    void generatedKeys() {
        assertContains(Golden.capture(out -> GeneratedKeysExample.demo(out, DB)), "-> id 5", "next insert -> id 6");
    }

    /** Lesson 7. */
    @Test
    void callable() {
        assertContains(Golden.capture(out -> CallableExample.demo(out, DB)),
                "before: 450.00", "new price 49.50", "after -> 495.00", "unknown procedure -> SQLException");
    }

    /** Lesson 8. */
    @Test
    void metadata() {
        assertContains(Golden.capture(out -> MetadataExample.demo(out, DB)), "primary key: id", "unique: isbn");
    }

    /** Lesson 9 (about 3 seconds: it waits past the leak threshold on purpose). */
    @Test
    void pooling() {
        assertContains(Golden.capture(out -> PoolingExample.demo(out, DB)),
                "<= pool size 3: true", "SQLTransientConnectionException after 500 ms", "connection still valid: true");
    }

    /** Lesson 10. */
    @Test
    void errors() {
        assertContains(Golden.capture(out -> ErrorHandlingExample.demo(out, DB)),
                "isUniqueViolation: true", "cause found by walking the chain is a unique violation: true",
                "attempt 3 succeeded", "not retryable");
    }
}
