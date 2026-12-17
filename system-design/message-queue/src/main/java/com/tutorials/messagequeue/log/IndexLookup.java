package com.tutorials.messagequeue.log;

/**
 * Where an offset lives on disk and what it cost to find it.
 *
 * @param segmentBaseOffset base offset of the segment that holds it
 * @param segmentFile       Kafka-style file name, for example {@code 00000000000000000042.log}
 * @param offset            the offset looked up
 * @param indexedOffset     offset of the index entry the scan started from (the segment base when none applied)
 * @param indexedPosition   byte position of that entry
 * @param position          byte position of the record itself
 * @param recordsScanned    records read after the index entry to reach it (at most about one interval)
 *
 * @author Animesh Kumar Dubey
 */
public record IndexLookup(long segmentBaseOffset, String segmentFile, long offset, long indexedOffset,
                          long indexedPosition, long position, long recordsScanned) {
}
