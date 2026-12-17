package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.messagequeue.log.OffsetOutOfRangeException;
import com.tutorials.messagequeue.log.PartitionLog;
import com.tutorials.messagequeue.log.Record;
import com.tutorials.messagequeue.log.RetentionPolicy;
import com.tutorials.messagequeue.log.TopicPartition;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Tag;

/**
 * Examples 1 and 4: the append-only partition log, its segments and retention.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PartitionLogTest {

    private static final TopicPartition TP = new TopicPartition("t", 0);

    private static PartitionLog log(int segmentBytes, long retentionBytes, long retentionMs) {
        return new PartitionLog(TP, new RetentionPolicy(segmentBytes, retentionBytes, retentionMs));
    }

    @Test
    void appendAssignsConsecutiveOffsetsFromZero() {
        PartitionLog log = log(1000, -1, -1);
        assertEquals(0, log.append("k", "a", 10).offset());
        assertEquals(1, log.append(null, "b", 11).offset());
        assertEquals(2, log.logEndOffset());
        assertEquals(0, log.logStartOffset());
        assertEquals(3, log.bytes()); // "k" + "a" + "b"
    }

    @Test
    void readReturnsRecordsFromAnOffsetUpToMax() {
        PartitionLog log = log(1000, -1, -1);
        for (int i = 0; i < 5; i++) {
            log.append(null, "v" + i, i);
        }
        assertEquals(List.of("v2", "v3"), log.read(2, 2).stream().map(Record::value).toList());
        assertEquals(List.of("v4"), log.read(4, 10).stream().map(Record::value).toList());
        assertTrue(log.read(5, 10).isEmpty(), "reading at the end is an empty poll, not an error");
    }

    @Test
    void readOutsideTheLogIsOutOfRange() {
        PartitionLog log = log(1000, -1, -1);
        log.append(null, "x", 0);
        OffsetOutOfRangeException e = assertThrows(OffsetOutOfRangeException.class, () -> log.read(2, 1));
        assertEquals(2, e.requested());
        assertEquals(1, e.logEndOffset());
        assertThrows(OffsetOutOfRangeException.class, () -> log.read(-1, 1));
        assertThrows(IllegalArgumentException.class, () -> log.read(0, 0));
        assertThrows(IllegalArgumentException.class, () -> log.append("k", null, 0));
    }

    @Test
    void segmentsRollWhenTheActiveOneWouldOverflow() {
        PartitionLog log = log(10, -1, -1);
        for (int i = 0; i < 6; i++) {
            log.append(null, "abcd", i); // 4 bytes each: two fit in a 10-byte segment
        }
        assertEquals(List.of(0L, 2L, 4L), log.segmentBaseOffsets());
        // Reads cross segment boundaries transparently.
        assertEquals(List.of(1L, 2L, 3L), log.read(1, 3).stream().map(Record::offset).toList());
    }

    @Test
    void aRecordLargerThanASegmentStillGetsItsOwnSegment() {
        PartitionLog log = log(4, -1, -1);
        log.append(null, "a", 0);
        log.append(null, "this is far too big", 1);
        log.append(null, "b", 2);
        assertEquals(List.of(0L, 1L, 2L), log.segmentBaseOffsets());
    }

    @Test
    void sizeRetentionDeletesOldestSegmentsButKeepsAtLeastTheLimit() {
        PartitionLog log = log(10, 12, -1);
        for (int i = 0; i < 8; i++) {
            log.append(null, "abcd", i); // segments [0,1] [2,3] [4,5] [6,7], 8 bytes each
        }
        assertEquals(32, log.bytes());
        assertEquals(2, log.applyRetention(100)); // 32 -> 24 -> 16; 16 - 8 < 12 stops
        assertEquals(4, log.logStartOffset());
        assertEquals(16, log.bytes());
        assertEquals(8, log.logEndOffset(), "deleting never changes the end offset");
    }

    @Test
    void ageRetentionDeletesSegmentsWhoseNewestRecordIsTooOld() {
        PartitionLog log = log(10, -1, 1_000);
        log.append(null, "abcd", 0);
        log.append(null, "abcd", 500);   // segment 0 newest = 500
        log.append(null, "abcd", 900);
        log.append(null, "abcd", 1_400); // segment 2 newest = 1400
        log.append(null, "abcd", 2_000); // active segment
        assertEquals(0, log.applyRetention(1_500), "500 is exactly 1000 old: not yet");
        assertEquals(1, log.applyRetention(1_501));
        assertEquals(2, log.logStartOffset());
        assertEquals(1, log.applyRetention(10_000), "the active segment is never deleted");
        assertEquals(List.of(4L), log.segmentBaseOffsets());
    }

    @Test
    void keepForeverNeverDeletes() {
        PartitionLog log = new PartitionLog(TP, RetentionPolicy.keepForever(4));
        for (int i = 0; i < 5; i++) {
            log.append(null, "abcd", i);
        }
        assertEquals(0, log.applyRetention(Long.MAX_VALUE));
        assertEquals(5, log.segmentBaseOffsets().size());
    }

    @Test
    void policyAndRecordValidation() {
        assertThrows(IllegalArgumentException.class, () -> new RetentionPolicy(0, -1, -1));
        assertThrows(IllegalArgumentException.class, () -> new RetentionPolicy(10, -2, -1));
        assertThrows(IllegalArgumentException.class, () -> new TopicPartition("", 0));
        assertThrows(IllegalArgumentException.class, () -> new TopicPartition("t", -1));
        assertEquals("orders-2", new TopicPartition("orders", 2).toString());
        assertEquals(5, Record.sizeOf("é", "abc"), "sizes are UTF-8 bytes");
    }
}
