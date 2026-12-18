package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.kafka.core.TopicPartition;
import com.tutorials.kafka.consumer.OffsetStore;
import com.tutorials.kafka.log.LogConfig;
import com.tutorials.kafka.log.OffsetOutOfRangeException;
import com.tutorials.kafka.log.PartitionLog;
import com.tutorials.kafka.log.Record;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The partition log: offsets, segments, retention, compaction, truncation.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class LogTest {

    private static final long SEC = 1_000_000;

    private static PartitionLog filled(LogConfig cfg, int n) {
        PartitionLog log = new PartitionLog(cfg);
        for (int i = 0; i < n; i++) {
            log.append("k" + (i % 5), "v" + i, i * SEC, -1, -1, 0, i * SEC);
        }
        return log;
    }

    @Test
    void offsetsAreDenseAndSegmentsRollBySize() {
        PartitionLog log = filled(LogConfig.defaults().withSegmentBytes(200), 30);
        assertEquals(30, log.logEndOffset());
        assertTrue(log.segments().size() > 3);
        long expected = 0;
        for (var s : log.segments()) {
            assertEquals(expected, s.baseOffset());
            assertTrue(s.bytes() <= 200);
            expected = s.lastOffset() + 1;
        }
        List<Record> read = log.read(10, 5, log.logEndOffset());
        assertEquals(List.of(10L, 11L, 12L, 13L, 14L), read.stream().map(Record::offset).toList());
    }

    @Test
    void readUpToStopsAtTheBoundGiven() {
        PartitionLog log = filled(LogConfig.defaults(), 10);
        assertEquals(6, log.read(0, 100, 6).size());
        assertEquals(0, log.read(10, 100, 10).size());
    }

    @Test
    void timeRetentionDeletesWholeOldSegmentsOnly() {
        PartitionLog log = filled(LogConfig.defaults().withSegmentBytes(200).withRetention(10 * SEC, -1), 30);
        var r = log.enforceRetention(30 * SEC);
        assertTrue(r.segments() > 0);
        assertEquals(log.segments().get(0).baseOffset(), log.logStartOffset());
        assertTrue(log.logStartOffset() <= 20, "a segment with a record newer than 10 s survives");
        OffsetOutOfRangeException e = assertThrows(OffsetOutOfRangeException.class,
                () -> log.read(0, 10, log.logEndOffset()));
        assertEquals(log.logStartOffset(), e.logStart());
    }

    @Test
    void sizeRetentionKeepsTheLogUnderTheLimitPlusOneSegment() {
        PartitionLog log = filled(LogConfig.defaults().withSegmentBytes(200).withRetention(-1, 500), 60);
        log.enforceRetention(0);
        assertTrue(log.sizeBytes() < 500 + 200, "size " + log.sizeBytes());
        assertEquals(60, log.logEndOffset());
    }

    @Test
    void theActiveSegmentIsNeverDeleted() {
        PartitionLog log = filled(LogConfig.defaults().withRetention(0, 0), 5);
        log.enforceRetention(100 * SEC);
        assertEquals(5, log.recordCount());
    }

    @Test
    void compactionKeepsTheLatestValuePerKeyAtItsOriginalOffset() {
        PartitionLog log = filled(LogConfig.defaults().withSegmentBytes(150).compacted(SEC), 40);
        log.append("k9", "x", 40 * SEC, -1, -1, 0, 40 * SEC); // keep k0..k4 latest in sealed segments
        var r = log.compact(41 * SEC);
        assertTrue(r.recordsAfter() < r.recordsBefore());
        List<Record> left = log.read(log.logStartOffset(), 100, log.logEndOffset());
        for (int k = 0; k < 5; k++) {
            String key = "k" + k;
            List<Record> forKey = left.stream().filter(x -> x.key().equals(key)).toList();
            assertEquals(1, forKey.size(), key);
            assertEquals(35 + k, forKey.get(0).offset(), "the newest " + key + " keeps its offset");
        }
        assertEquals(41, log.logEndOffset());
    }

    @Test
    void tombstonesStayForDeleteRetentionThenGo() {
        PartitionLog log = new PartitionLog(LogConfig.defaults().withSegmentBytes(120).compacted(10 * SEC));
        log.append("a", "1", 0, -1, -1, 0, 0);
        log.append("a", null, SEC, -1, -1, 0, SEC);
        for (int i = 0; i < 6; i++) {
            log.append("b", "x" + i, 2 * SEC, -1, -1, 0, 2 * SEC);
        }
        log.compact(5 * SEC);
        assertTrue(log.read(0, 100, log.logEndOffset()).stream().anyMatch(r -> r.key().equals("a") && r.tombstone()));
        var r = log.compact(20 * SEC);
        assertEquals(1, r.tombstonesRemoved());
        assertTrue(log.read(log.logStartOffset(), 100, log.logEndOffset()).stream().noneMatch(x -> x.key().equals("a")));
    }

    @Test
    void truncateReturnsTheRemovedSuffix() {
        PartitionLog log = filled(LogConfig.defaults(), 10);
        List<Record> removed = log.truncateTo(7);
        assertEquals(List.of(7L, 8L, 9L), removed.stream().map(Record::offset).toList());
        assertEquals(7, log.logEndOffset());
        log.append("k", "new", 0, -1, -1, 1, 0);
        assertEquals(7, log.recordAt(7).offset());
        assertEquals("new", log.recordAt(7).value());
    }

    @Test
    void replicaAppendKeepsLeaderOffsetsAndRefusesGoingBack() {
        PartitionLog leader = filled(LogConfig.defaults(), 5);
        PartitionLog follower = new PartitionLog(LogConfig.defaults());
        List<Record> copy = new ArrayList<>(leader.read(0, 10, 5));
        for (Record r : copy) {
            follower.appendReplica(r, 0);
        }
        assertEquals(5, follower.logEndOffset());
        assertThrows(IllegalStateException.class, () -> follower.appendReplica(copy.get(0), 0));
    }

    @Test
    void offsetStoreReplaysTheLatestCommitAndCompacts() {
        OffsetStore store = new OffsetStore();
        TopicPartition tp = new TopicPartition("events", 3);
        for (int i = 1; i <= 100; i++) {
            store.commit("g", tp, i, i);
        }
        assertEquals(100, store.committed("g", tp));
        assertEquals(-1, store.committed("other", tp));
        assertEquals(100L, store.replay().get("g/events-3"));
        assertNull(store.replay().get("other/events-3"));
    }
}
