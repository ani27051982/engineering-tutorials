package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.hibernate7.batching.BatchingLesson;
import com.tutorials.hibernate7.support.JdbcCounts;
import com.tutorials.hibernate7.support.Library;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for lesson 11: batches per strategy.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class BatchingLessonTest {

    /** 1 author + 50 books in batches of 20: author, 20, 20, 10. */
    @Test
    void sequenceIdsAreBatched() {
        try (Library library = BatchingLesson.open("unit_batching_seq", true)) {
            Object[] result = BatchingLesson.insertBooks(library, 50, 20);
            JdbcCounts counts = (JdbcCounts) result[0];
            assertEquals(4, counts.batches());
            assertEquals(51, counts.batchedRows());
            assertEquals(21, result[1], "flush+clear keeps the session small");
        }
    }

    /** IDENTITY: one INSERT per row, never a batch. */
    @Test
    void identityIdsAreNotBatched() {
        try (Library library = BatchingLesson.open("unit_batching_identity", true)) {
            JdbcCounts counts = BatchingLesson.insertTags(library, 30);
            assertEquals(0, counts.batches());
            assertEquals(30, counts.executions());
        }
    }

    /** Ordering inserts turns 21 one-row batches into 3. */
    @Test
    void orderInsertsGroupsByTable() {
        try (Library unordered = BatchingLesson.open("unit_batching_unordered", false)) {
            assertEquals(21, BatchingLesson.insertInterleaved(unordered, 10).batches());
        }
        try (Library ordered = BatchingLesson.open("unit_batching_ordered", true)) {
            assertEquals(3, BatchingLesson.insertInterleaved(ordered, 10).batches());
        }
    }

    /** Hibernate 7: StatelessSession.insert() runs at once; insertMultiple() batches. */
    @Test
    void statelessSessionBatchesOnlyWithInsertMultiple() {
        try (Library library = BatchingLesson.open("unit_batching_stateless", true)) {
            assertEquals(0, BatchingLesson.statelessInsert(library, 30).batches());
            JdbcCounts multiple = BatchingLesson.statelessInsertMultiple(library, 30);
            assertEquals(2, multiple.batches());
            assertEquals(30, multiple.batchedRows());
        }
    }
}
