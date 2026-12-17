package regression;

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
 * Regression suite, part 1: every demo's walkthrough on H2 must match its golden file under
 * {@code tests/regression/golden}, so a change in behaviour (ours or a driver upgrade's) shows up
 * as a readable diff. Always H2, whatever {@code DB} says: the other databases print
 * vendor-specific values (product versions, update counts) that the integration suite checks
 * line by line instead.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class GoldenOutputTest {

    private static final Databases H2 = Databases.H2;

    /** Lesson 1: drivers, URL forms, closing order. */
    @Test
    void connections() {
        Golden.assertMatches("connections", Golden.capture(out -> ConnectionsExample.demo(out, H2)));
    }

    /** Lesson 2: injection and its fix. */
    @Test
    void statements() {
        Golden.assertMatches("statements", Golden.capture(out -> StatementsExample.demo(out, H2)));
    }

    /** Lesson 3: navigation, NULLs, mapping, scrolling. */
    @Test
    void resultSets() {
        Golden.assertMatches("resultsets", Golden.capture(out -> ResultSetExample.demo(out, H2)));
    }

    /** Lesson 4: commit, rollback, savepoint, isolation. */
    @Test
    void transactions() {
        Golden.assertMatches("transactions", Golden.capture(out -> TransactionsExample.demo(out, H2)));
    }

    /** Lesson 5: batch counts. */
    @Test
    void batch() {
        Golden.assertMatches("batch", Golden.capture(out -> BatchExample.demo(out, H2)));
    }

    /** Lesson 6: generated keys. */
    @Test
    void generatedKeys() {
        Golden.assertMatches("generatedkeys", Golden.capture(out -> GeneratedKeysExample.demo(out, H2)));
    }

    /** Lesson 7: H2 Java aliases called through CallableStatement. */
    @Test
    void callable() {
        Golden.assertMatches("callable", Golden.capture(out -> CallableExample.demo(out, H2)));
    }

    /** Lesson 8: metadata (includes the H2 version, so a driver upgrade updates this file). */
    @Test
    void metadata() {
        Golden.assertMatches("metadata", Golden.capture(out -> MetadataExample.demo(out, H2)));
    }

    /** Lesson 9: pool behaviour (only deterministic facts are printed). */
    @Test
    void pooling() {
        Golden.assertMatches("pooling", Golden.capture(out -> PoolingExample.demo(out, H2)));
    }

    /** Lesson 10: SQLState, chain, retry. */
    @Test
    void errors() {
        Golden.assertMatches("errors", Golden.capture(out -> ErrorHandlingExample.demo(out, H2)));
    }
}
