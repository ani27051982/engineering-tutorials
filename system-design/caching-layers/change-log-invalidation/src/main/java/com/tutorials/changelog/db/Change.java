package com.tutorials.changelog.db;

/**
 * One committed change in the commit log: the row before and after it, as a row-based binlog or
 * logical decoding gives it.
 *
 * @param partition   log partition (one per database shard)
 * @param position    place in that partition, from 0
 * @param version     commit version, strictly increasing over all partitions
 * @param before      the old row, null for an insert
 * @param after       the new row, null for a delete
 * @param committedAt commit time in microseconds
 * @author Animesh Kumar Dubey
 */
public record Change(int partition, long position, long version, Row before, Row after, long committedAt) {
}
