package unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.hibernate6.locking.LockingLesson;
import com.tutorials.hibernate6.support.Library;
import com.tutorials.hibernate6.support.SampleData;
import com.tutorials.hibernate6.support.SqlLog;
import jakarta.persistence.LockModeType;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for lesson 10: version conflicts and lock SQL.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class LockingLessonTest {

    /** The second writer loses; the first writer's change and version survive. */
    @Test
    void secondWriterGetsOptimisticLockException() {
        SqlLog log = new SqlLog();
        try (Library library = LockingLesson.open("unit_locking", log)) {
            SampleData.seed(library);
            String result = LockingLesson.concurrentUpdate(library);
            assertTrue(result.contains("OptimisticLockException <- StaleObjectStateException"), result);
            assertTrue(result.endsWith("'Java Puzzlers' 29.99 version 1"), result);
            assertTrue(LockingLesson.staleMerge(library).contains("StaleObjectStateException"));
            assertArrayEquals(new int[] {0, 1}, LockingLesson.forceIncrement(library));
            String sql = LockingLesson.pessimisticSql(library, log, LockModeType.PESSIMISTIC_WRITE, Map.of());
            // "for update" on most databases, "with (updlock" on SQL Server
            String lower = sql.toLowerCase(Locale.ROOT);
            assertTrue(lower.contains("for update") || lower.contains("updlock"), sql);
        }
    }
}
