//! Immutable sorted string tables (SSTables).
//!
//! A flushed memtable becomes one SSTable and is never changed again;
//! compaction replaces whole tables with new ones. One table is:
//!
//! * a **data section**: entries sorted by key, encoded with
//!   [`crate::codec`];
//! * a **sparse index**: the key and byte offset of every
//!   `index_interval`-th entry. A lookup binary-searches the index and
//!   reads one *block* (the entries between two index points) instead of
//!   the whole table, and the index stays small enough to keep in memory;
//! * a **Bloom filter** over the keys ([`crate::bloom`]), so most tables
//!   that do not hold a key are skipped without reading any data;
//! * the smallest and largest key, so a lookup outside the range is free.
//!
//! The table is kept as bytes in memory (the "file") and decoded block by
//! block on reads, so the counts of blocks read are honest.
//!
//! Author: Animesh Kumar Dubey

use crate::bloom::Bloom;
use crate::codec::{Entry, Reader};

/// The result of one table lookup.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Probe {
    /// The key is outside the table's key range (no IO).
    OutOfRange,
    /// The Bloom filter said no (no IO).
    BloomSkip,
    /// One block was read and held the key.
    Found(Entry),
    /// One block was read and did not hold the key (a Bloom false positive).
    FalsePositive,
}

/// One immutable table.
#[derive(Debug, Clone)]
pub struct SsTable {
    id: u64,
    data: Vec<u8>,
    index: Vec<(String, usize)>,
    bloom: Bloom,
    min_key: String,
    max_key: String,
    entries: usize,
    min_seq: u64,
    max_seq: u64,
}

impl SsTable {
    /// Build a table from entries sorted by key (one per key).
    pub fn build(id: u64, entries: &[Entry], index_interval: usize, bloom_bits: usize) -> Self {
        assert!(!entries.is_empty(), "an SSTable holds at least one entry");
        debug_assert!(entries.windows(2).all(|w| w[0].key < w[1].key));
        let mut data = Vec::new();
        let mut index = Vec::new();
        let mut bloom = Bloom::new(entries.len(), bloom_bits);
        for (i, e) in entries.iter().enumerate() {
            if i % index_interval.max(1) == 0 {
                index.push((e.key.clone(), data.len()));
            }
            bloom.insert(&e.key);
            e.encode_into(&mut data);
        }
        SsTable {
            id,
            data,
            index,
            bloom,
            min_key: entries[0].key.clone(),
            max_key: entries[entries.len() - 1].key.clone(),
            entries: entries.len(),
            min_seq: entries.iter().map(|e| e.seq).min().unwrap_or(0),
            max_seq: entries.iter().map(|e| e.seq).max().unwrap_or(0),
        }
    }

    /// The table's id (higher was written later).
    pub fn id(&self) -> u64 {
        self.id
    }

    /// Entries in the table.
    pub fn len(&self) -> usize {
        self.entries
    }

    /// Always false: a table holds at least one entry.
    pub fn is_empty(&self) -> bool {
        self.entries == 0
    }

    /// Smallest key.
    pub fn min_key(&self) -> &str {
        &self.min_key
    }

    /// Largest key.
    pub fn max_key(&self) -> &str {
        &self.max_key
    }

    /// Lowest write sequence in the table.
    pub fn min_seq(&self) -> u64 {
        self.min_seq
    }

    /// Highest write sequence in the table.
    pub fn max_seq(&self) -> u64 {
        self.max_seq
    }

    /// Bytes of the data section.
    pub fn data_bytes(&self) -> usize {
        self.data.len()
    }

    /// Bytes on disk: data, index (key plus an 8-byte offset per point)
    /// and the Bloom filter.
    pub fn size_bytes(&self) -> usize {
        self.data.len()
            + self.index.iter().map(|(k, _)| k.len() + 12).sum::<usize>()
            + self.bloom.size_bytes()
    }

    /// Whether the key range overlaps `[lo, hi]`.
    pub fn overlaps(&self, lo: &str, hi: &str) -> bool {
        self.min_key.as_str() <= hi && lo <= self.max_key.as_str()
    }

    /// Whether the table may hold `key` (range and Bloom filter, no IO).
    pub fn may_contain(&self, key: &str) -> bool {
        self.min_key.as_str() <= key && key <= self.max_key.as_str() && self.bloom.may_contain(key)
    }

    /// Look `key` up, reading at most one block.
    pub fn probe(&self, key: &str) -> Probe {
        if key < self.min_key.as_str() || key > self.max_key.as_str() {
            return Probe::OutOfRange;
        }
        if !self.bloom.may_contain(key) {
            return Probe::BloomSkip;
        }
        // The last index point at or before the key starts its block.
        let i = self.index.partition_point(|(k, _)| k.as_str() <= key) - 1;
        let start = self.index[i].1;
        let end = self.index.get(i + 1).map_or(self.data.len(), |p| p.1);
        let mut r = Reader::new(&self.data[start..end]);
        while r.remaining() > 0 {
            let e = Entry::decode(&mut r).expect("tables are written whole");
            if e.key == key {
                return Probe::Found(e);
            }
            if e.key.as_str() > key {
                break;
            }
        }
        Probe::FalsePositive
    }

    /// Every entry, in key order (a full scan, as compaction does).
    pub fn entries(&self) -> Vec<Entry> {
        let mut r = Reader::new(&self.data);
        let mut out = Vec::with_capacity(self.entries);
        while r.remaining() > 0 {
            out.push(Entry::decode(&mut r).expect("tables are written whole"));
        }
        out
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::node::Versioned;
    use crate::vclock::VClock;

    fn entries(n: u64) -> Vec<Entry> {
        (0..n)
            .map(|i| Entry {
                key: format!("key-{:04}", i * 2),
                seq: 100 + i,
                written_ms: 0,
                versions: vec![Versioned::new("v", VClock::from_entries(&[("a", 1)]))],
            })
            .collect()
    }

    #[test]
    fn probe_reads_one_block_and_skips_by_range_and_bloom() {
        let es = entries(100);
        let t = SsTable::build(1, &es, 16, 10);
        assert_eq!((t.len(), t.min_seq(), t.max_seq()), (100, 100, 199));
        assert_eq!((t.min_key(), t.max_key()), ("key-0000", "key-0198"));
        for e in &es {
            assert_eq!(t.probe(&e.key), Probe::Found(e.clone()));
        }
        assert_eq!(t.probe("a"), Probe::OutOfRange);
        assert_eq!(t.probe("key-9999"), Probe::OutOfRange);
        // Odd keys are inside the range but absent: mostly Bloom skips.
        let odd: Vec<Probe> = (0..99)
            .map(|i| t.probe(&format!("key-{:04}", i * 2 + 1)))
            .collect();
        let skips = odd.iter().filter(|p| **p == Probe::BloomSkip).count();
        assert!(skips >= 95, "{skips}");
        assert!(odd
            .iter()
            .all(|p| matches!(p, Probe::BloomSkip | Probe::FalsePositive)));
        assert_eq!(t.entries(), es);
        assert!(t.size_bytes() > t.data_bytes());
        assert!(t.overlaps("key-0100", "zzz") && !t.overlaps("x", "z"));
    }
}
