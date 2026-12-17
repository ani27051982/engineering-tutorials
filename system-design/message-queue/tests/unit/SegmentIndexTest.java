package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.messagequeue.log.IndexLookup;
import com.tutorials.messagequeue.log.LogSegment;
import com.tutorials.messagequeue.log.OffsetOutOfRangeException;
import com.tutorials.messagequeue.log.PartitionLog;
import com.tutorials.messagequeue.log.RetentionPolicy;
import com.tutorials.messagequeue.log.TopicPartition;
import java.util.OptionalLong;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Segment files with a sparse offset index and a time index.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SegmentIndexTest {

    /** 10-byte records ("k" + 9-byte value), one every 100 ms. */
    private static PartitionLog log(int segmentBytes, int indexInterval, int records) {
        PartitionLog log = new PartitionLog(new TopicPartition("t", 0), RetentionPolicy.keepForever(segmentBytes),
                indexInterval);
        for (int i = 0; i < records; i++) {
            log.append("k", String.format("value-%03d", i), 10_000 + 100L * i);
        }
        return log;
    }

    @Test
    void indexIsSparseOneEntryPerIntervalOfBytes() {
        PartitionLog log = log(1_000_000, 50, 100); // 1000 bytes, one segment
        LogSegment s = log.segments().getFirst();
        // An entry once more than 50 bytes went in since the last one: every 6th record.
        assertEquals(16, s.offsetIndexEntries().size());
        assertEquals(6, s.offsetIndexEntries().getFirst()[0]);
        assertEquals(60, s.offsetIndexEntries().getFirst()[1], "byte position of offset 6");
        assertEquals(s.offsetIndexEntries().size(), s.timeIndexEntries().size());
    }

    @Test
    void lookupScansAtMostOneIntervalAfterTheIndexEntry() {
        PartitionLog log = log(1_000_000, 50, 100);
        for (long o = 0; o < 100; o++) {
            IndexLookup l = log.lookup(o);
            assertEquals(o * 10, l.position());
            assertTrue(l.recordsScanned() <= 5, "offset " + o + " scanned " + l.recordsScanned());
            assertTrue(l.indexedOffset() <= o);
        }
        IndexLookup l = log.lookup(17);
        assertEquals(12, l.indexedOffset());
        assertEquals(120, l.indexedPosition());
        assertEquals(5, l.recordsScanned());
    }

    @Test
    void lookupFindsTheRightSegmentFile() {
        PartitionLog log = log(100, 30, 35); // 10 records per segment
        IndexLookup l = log.lookup(23);
        assertEquals("00000000000000000020.log", l.segmentFile());
        assertEquals(20, l.segmentBaseOffset());
        assertEquals(30, l.position(), "positions restart at 0 in every segment file");
        assertEquals("00000000000000000020.index", LogSegment.fileName(20, ".index"));
        assertThrows(OffsetOutOfRangeException.class, () -> log.lookup(35));
    }

    @Test
    void offsetForTimestampReturnsTheFirstRecordAtOrAfterIt() {
        PartitionLog log = log(100, 30, 35);
        assertEquals(OptionalLong.of(0), log.offsetForTimestamp(0));
        assertEquals(OptionalLong.of(13), log.offsetForTimestamp(11_250)); // 13 is at 11_300
        assertEquals(OptionalLong.of(20), log.offsetForTimestamp(12_000)); // exactly on a record
        assertEquals(OptionalLong.of(34), log.offsetForTimestamp(13_400));
        assertEquals(OptionalLong.empty(), log.offsetForTimestamp(13_401), "nothing that new yet");
    }

    @Test
    void timeLookupSkipsSegmentsDeletedByRetention() {
        PartitionLog log = new PartitionLog(new TopicPartition("t", 0), new RetentionPolicy(100, 150, -1), 30);
        for (int i = 0; i < 35; i++) {
            log.append("k", String.format("value-%03d", i), 10_000 + 100L * i);
        }
        log.applyRetention(0);
        assertEquals(20, log.logStartOffset());
        assertEquals(OptionalLong.of(20), log.offsetForTimestamp(0), "the oldest stored record now");
    }
}
