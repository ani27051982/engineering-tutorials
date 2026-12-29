//! One node's storage engine: a log-structured merge tree (LSM tree).
//!
//! This is the shape of the engine inside Cassandra, Riak (LevelDB),
//! ScyllaDB and RocksDB-based stores:
//!
//! ```text
//! put ──► WAL (append, fsync) ──► memtable (sorted, in memory)
//!                                     │ full
//!                                     ▼
//!                                flush ──► SSTable (immutable, sorted,
//!                                          sparse index + Bloom filter)
//!                                     │ too many / too big
//!                                     ▼
//!                                compaction: merge tables, keep the
//!                                newest entry per key, drop old tombstones
//! get ──► memtable ──► SSTables newest first (Bloom filter, one block each)
//! ```
//!
//! Writes are sequential appends, so they are cheap; the price is paid
//! later by compaction (**write amplification**: bytes written to disk per
//! byte the user wrote), by reads that may consult several tables (**read
//! amplification**: blocks read per lookup) and by old versions waiting to
//! be compacted away (**space amplification**: bytes on disk per byte of
//! live data). The two compaction styles trade these against each other:
//!
//! * [`Compaction::SizeTiered`] (Cassandra's default, "STCS"): when
//!   `min_threshold` tables of similar size exist, merge them into one.
//!   Each byte is rewritten about once per size tier, so write
//!   amplification is low; but a key can sit in one table of every tier,
//!   and overwritten values linger until their tier merges.
//! * [`Compaction::Leveled`] (LevelDB, RocksDB, Cassandra's LCS): flushed
//!   tables land in L0; L0 is merged into L1, and each level Li holds at
//!   most `base_bytes * fanout^(i-1)` in non-overlapping tables, so a
//!   lookup reads at most one table per level and little stale data
//!   survives. A byte is rewritten up to `fanout` times per level, so
//!   write amplification is high.
//!
//! **Tombstones and the grace period.** A delete is an entry whose
//! versions are all tombstones. Compaction may drop it only when
//! `gc_grace_ms` has passed since the delete *and* no table outside the
//! compaction may still hold an older value for the key (otherwise
//! dropping the tombstone would bring that value back). The grace period
//! must be longer than the longest a replica can miss the delete and not
//! be repaired, or anti-entropy copies the old value back from it (see the
//! regression `tombstone_purged_before_repair_resurrects_the_key`).
//!
//! Time is virtual ([`Engine::set_now`]) so tests are deterministic.
//!
//! Author: Animesh Kumar Dubey

use crate::codec::Entry;
use crate::node::Versioned;
use crate::sstable::{Probe, SsTable};
use crate::vclock::VClock;
use crate::wal::{Damage, Wal};
use std::cell::Cell;
use std::collections::BTreeMap;

/// How tables are merged.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Compaction {
    /// Merge `min_threshold` (up to `max_threshold`) tables of similar size.
    SizeTiered {
        /// Tables of one size tier needed to start a merge.
        min_threshold: usize,
        /// Most tables merged at once.
        max_threshold: usize,
    },
    /// Levels of non-overlapping tables, each `fanout` times the last.
    Leveled {
        /// L0 tables that trigger a merge into L1.
        l0_trigger: usize,
        /// Target size of L1 in bytes.
        base_bytes: usize,
        /// Size ratio between consecutive levels.
        fanout: usize,
        /// Target size of one output table in bytes.
        table_bytes: usize,
    },
}

impl Compaction {
    /// The usual size-tiered settings: 4 to 32 tables per merge.
    pub const SIZE_TIERED: Compaction = Compaction::SizeTiered {
        min_threshold: 4,
        max_threshold: 32,
    };

    /// `"size-tiered"` or `"leveled"`.
    pub fn name(&self) -> &'static str {
        match self {
            Compaction::SizeTiered { .. } => "size-tiered",
            Compaction::Leveled { .. } => "leveled",
        }
    }
}

/// Engine settings.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct EngineConfig {
    /// Flush the memtable when it holds this many bytes.
    pub memtable_bytes: usize,
    /// fsync the WAL every this many records (1 = every write).
    pub wal_sync_every: usize,
    /// Compaction style.
    pub compaction: Compaction,
    /// How long a tombstone must live before compaction may drop it.
    pub gc_grace_ms: u64,
    /// Bloom filter bits per key.
    pub bloom_bits_per_key: usize,
    /// Entries between sparse-index points (one block).
    pub index_interval: usize,
}

impl Default for EngineConfig {
    /// 4 KB memtable, fsync every write, size-tiered compaction, a 10-day
    /// grace period (Cassandra's default), 10 Bloom bits per key, a
    /// sparse-index point every 16 entries.
    fn default() -> Self {
        EngineConfig {
            memtable_bytes: 4 * 1024,
            wal_sync_every: 1,
            compaction: Compaction::SIZE_TIERED,
            gc_grace_ms: 10 * 86_400_000,
            bloom_bits_per_key: 10,
            index_interval: 16,
        }
    }
}

/// Counters since the engine was created.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct EngineStats {
    /// Writes.
    pub puts: u64,
    /// Bytes the user wrote (encoded entries).
    pub user_bytes: u64,
    /// Bytes appended to the WAL (with framing).
    pub wal_bytes: u64,
    /// Memtable flushes.
    pub flushes: u64,
    /// Bytes written by flushes.
    pub flush_bytes: u64,
    /// Compactions (merges of two or more tables, or rewrites).
    pub compactions: u64,
    /// Bytes read by compactions.
    pub compaction_read_bytes: u64,
    /// Bytes written by compactions.
    pub compaction_write_bytes: u64,
    /// Tombstones dropped by compaction after their grace period.
    pub tombstones_purged: u64,
    /// Lookups.
    pub gets: u64,
    /// Tables consulted (range or Bloom check) by lookups.
    pub tables_checked: u64,
    /// Blocks read by lookups (each one a disk read).
    pub blocks_read: u64,
    /// Blocks read that did not hold the key (Bloom false positives).
    pub false_positives: u64,
    /// Crash recoveries.
    pub recoveries: u64,
    /// WAL records replayed by recoveries.
    pub replayed_records: u64,
    /// WAL bytes dropped by recoveries (torn or corrupt tails).
    pub wal_dropped_bytes: u64,
}

impl EngineStats {
    /// Bytes written to disk (WAL, flushes, compactions) per user byte.
    pub fn write_amplification(&self) -> f64 {
        ratio(
            self.wal_bytes + self.flush_bytes + self.compaction_write_bytes,
            self.user_bytes,
        )
    }

    /// Like [`EngineStats::write_amplification`] without the WAL (what
    /// compaction alone costs, the number usually quoted for an LSM tree).
    pub fn table_write_amplification(&self) -> f64 {
        ratio(
            self.flush_bytes + self.compaction_write_bytes,
            self.user_bytes,
        )
    }

    /// Blocks read per lookup.
    pub fn read_amplification(&self) -> f64 {
        ratio(self.blocks_read, self.gets)
    }
}

fn ratio(a: u64, b: u64) -> f64 {
    if b == 0 {
        0.0
    } else {
        a as f64 / b as f64
    }
}

/// What a crash recovery found in the WAL.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Recovery {
    /// Records replayed into the memtable.
    pub replayed: usize,
    /// Bytes dropped from the end of the log.
    pub dropped_bytes: usize,
    /// Why the tail was dropped, if it was.
    pub damage: Option<Damage>,
}

#[derive(Debug, Clone, Default)]
struct ReadCounters {
    gets: Cell<u64>,
    tables_checked: Cell<u64>,
    blocks_read: Cell<u64>,
    false_positives: Cell<u64>,
}

fn bump(c: &Cell<u64>) {
    c.set(c.get() + 1);
}

/// An LSM storage engine on a simulated disk.
#[derive(Debug, Clone)]
pub struct Engine {
    cfg: EngineConfig,
    wal: Wal,
    memtable: BTreeMap<String, Entry>,
    mem_bytes: usize,
    levels: Vec<Vec<SsTable>>,
    pointers: Vec<String>,
    next_seq: u64,
    next_table: u64,
    now_ms: u64,
    forgotten: VClock,
    stats: EngineStats,
    reads: ReadCounters,
}

impl Engine {
    /// An empty engine.
    pub fn new(cfg: EngineConfig) -> Self {
        Engine {
            wal: Wal::new(cfg.wal_sync_every),
            cfg,
            memtable: BTreeMap::new(),
            mem_bytes: 0,
            levels: vec![Vec::new()],
            pointers: vec![String::new()],
            next_seq: 1,
            next_table: 1,
            now_ms: 0,
            forgotten: VClock::new(),
            stats: EngineStats::default(),
            reads: ReadCounters::default(),
        }
    }

    /// The settings.
    pub fn config(&self) -> &EngineConfig {
        &self.cfg
    }

    /// Set the virtual time (writes are stamped with it; tombstone grace
    /// periods are measured against it).
    pub fn set_now(&mut self, ms: u64) {
        self.now_ms = ms;
    }

    /// The virtual time.
    pub fn now(&self) -> u64 {
        self.now_ms
    }

    /// The highest counter `node` has in any entry this engine purged or
    /// dropped. The entry is gone, but other replicas may still hold it, so
    /// a coordinator must not hand out these counters again. One number per
    /// node; a real engine keeps it in its manifest, next to the list of
    /// tables, so it survives a crash.
    pub fn forgotten(&self, node: &str) -> u64 {
        self.forgotten.get(node)
    }

    fn remember_counters(&mut self, dropped: &Entry) {
        for v in &dropped.versions {
            for (node, counter) in v.clock.entries() {
                if counter > self.forgotten.get(node) {
                    self.forgotten.set(node, counter);
                }
            }
        }
    }

    /// Write the full sibling set for `key` (replacing what was there).
    /// Returns the write's sequence number.
    pub fn put(&mut self, key: &str, versions: Vec<Versioned>) -> u64 {
        let seq = self.next_seq;
        self.next_seq += 1;
        let e = Entry {
            key: key.to_string(),
            seq,
            written_ms: self.now_ms,
            versions,
        };
        let len = e.encode().len();
        self.stats.puts += 1;
        self.stats.user_bytes += len as u64;
        self.stats.wal_bytes += self.wal.append(&e) as u64;
        self.insert_memtable(e, len);
        if self.mem_bytes >= self.cfg.memtable_bytes {
            self.flush();
        }
        seq
    }

    fn insert_memtable(&mut self, e: Entry, len: usize) {
        if let Some(old) = self.memtable.insert(e.key.clone(), e) {
            self.mem_bytes -= old.encode().len();
        }
        self.mem_bytes += len;
    }

    /// The newest entry for `key`, tombstones included (counts read stats).
    pub fn get_entry(&self, key: &str) -> Option<Entry> {
        bump(&self.reads.gets);
        if let Some(e) = self.memtable.get(key) {
            return Some(e.clone());
        }
        // L0 newest flush first, then one table per deeper level.
        let mut candidates: Vec<&SsTable> = self.levels[0].iter().collect();
        candidates.sort_by_key(|t| std::cmp::Reverse(t.max_seq()));
        for level in &self.levels[1..] {
            // Non-overlapping and sorted: at most one table can hold the key.
            let i = level.partition_point(|t| t.max_key() < key);
            if let Some(t) = level.get(i) {
                candidates.push(t);
            }
        }
        // Leveled: a key's copy in a shallower level is always newer than
        // one deeper down, so the first copy found is the answer.
        // Size-tiered: merged tables mix old and new writes, so keep going
        // until every remaining table is older than the best copy so far.
        let leveled = matches!(self.cfg.compaction, Compaction::Leveled { .. });
        let mut best: Option<Entry> = None;
        for t in candidates {
            if best
                .as_ref()
                .is_some_and(|b| leveled || b.seq > t.max_seq())
            {
                break;
            }
            bump(&self.reads.tables_checked);
            match t.probe(key) {
                Probe::OutOfRange | Probe::BloomSkip => {}
                Probe::Found(e) => {
                    bump(&self.reads.blocks_read);
                    if best.as_ref().is_none_or(|b| e.seq > b.seq) {
                        best = Some(e);
                    }
                }
                Probe::FalsePositive => {
                    bump(&self.reads.blocks_read);
                    bump(&self.reads.false_positives);
                }
            }
        }
        best
    }

    /// The versions held for `key`, or `None` if the engine has no entry
    /// (never written, or a tombstone already purged).
    pub fn get(&self, key: &str) -> Option<Vec<Versioned>> {
        self.get_entry(key).map(|e| e.versions)
    }

    /// The newest entry of every key (memtable and tables merged), without
    /// touching the read counters. This is a full scan.
    pub fn scan(&self) -> BTreeMap<String, Entry> {
        let mut out: BTreeMap<String, Entry> = BTreeMap::new();
        for t in self.levels.iter().flatten() {
            for e in t.entries() {
                if out.get(&e.key).is_none_or(|o| e.seq > o.seq) {
                    out.insert(e.key.clone(), e);
                }
            }
        }
        for (k, e) in &self.memtable {
            out.insert(k.clone(), e.clone());
        }
        out
    }

    /// Every key with an entry (tombstones included), in order.
    pub fn keys(&self) -> Vec<String> {
        self.scan().into_keys().collect()
    }

    /// Write the memtable out as an SSTable in L0 and start a new WAL
    /// segment. Then compact if the strategy says so.
    pub fn flush(&mut self) {
        if self.memtable.is_empty() {
            return;
        }
        let entries: Vec<Entry> = std::mem::take(&mut self.memtable).into_values().collect();
        self.mem_bytes = 0;
        let t = self.build_table(&entries);
        self.stats.flushes += 1;
        self.stats.flush_bytes += t.size_bytes() as u64;
        self.levels[0].push(t);
        // The flushed table is durable, so the log that covered it can go.
        self.wal.reset();
        self.compact();
    }

    fn build_table(&mut self, entries: &[Entry]) -> SsTable {
        let id = self.next_table;
        self.next_table += 1;
        SsTable::build(
            id,
            entries,
            self.cfg.index_interval,
            self.cfg.bloom_bits_per_key,
        )
    }

    /// Run compactions until the strategy is satisfied.
    fn compact(&mut self) {
        match self.cfg.compaction {
            Compaction::SizeTiered {
                min_threshold,
                max_threshold,
            } => while self.size_tiered_once(min_threshold.max(2), max_threshold.max(2)) {},
            Compaction::Leveled {
                l0_trigger,
                base_bytes,
                fanout,
                table_bytes,
            } => loop {
                if self.levels[0].len() >= l0_trigger.max(1) {
                    self.leveled_l0(table_bytes);
                    continue;
                }
                let over = (1..self.levels.len()).find(|&i| {
                    let target = base_bytes as u128 * (fanout.max(2) as u128).pow(i as u32 - 1);
                    self.level_bytes(i) as u128 > target
                });
                match over {
                    Some(i) => self.leveled_level(i, table_bytes),
                    None => break,
                }
            },
        }
    }

    /// Bytes in level `i`.
    pub fn level_bytes(&self, i: usize) -> usize {
        self.levels
            .get(i)
            .map_or(0, |l| l.iter().map(SsTable::size_bytes).sum())
    }

    /// Size-tiered: group tables whose sizes are within 50% of a tier's
    /// average and merge a tier that has enough of them (smallest first,
    /// the cheapest merge). Returns whether it merged.
    fn size_tiered_once(&mut self, min: usize, max: usize) -> bool {
        let mut order: Vec<usize> = (0..self.levels[0].len()).collect();
        order.sort_by_key(|&i| (self.levels[0][i].size_bytes(), self.levels[0][i].id()));
        let mut tiers: Vec<Vec<usize>> = Vec::new();
        for i in order {
            let size = self.levels[0][i].size_bytes();
            let fits = tiers.last().is_some_and(|tier| {
                let avg = tier
                    .iter()
                    .map(|&j| self.levels[0][j].size_bytes())
                    .sum::<usize>()
                    / tier.len();
                size * 2 >= avg && size * 2 <= avg * 3
            });
            if fits {
                tiers.last_mut().expect("checked").push(i);
            } else {
                tiers.push(vec![i]);
            }
        }
        let Some(tier) = tiers.into_iter().find(|t| t.len() >= min) else {
            return false;
        };
        let pick: Vec<usize> = tier.into_iter().take(max).collect();
        let mut inputs = Vec::new();
        let mut rest = Vec::new();
        for (i, t) in std::mem::take(&mut self.levels[0]).into_iter().enumerate() {
            if pick.contains(&i) {
                inputs.push(t);
            } else {
                rest.push(t);
            }
        }
        let merged = self.merge(&inputs, &rest);
        self.levels[0] = rest;
        if !merged.is_empty() {
            let t = self.build_table(&merged);
            self.stats.compaction_write_bytes += t.size_bytes() as u64;
            self.levels[0].push(t);
        }
        true
    }

    /// Leveled: merge every L0 table with the L1 tables they overlap.
    fn leveled_l0(&mut self, table_bytes: usize) {
        self.ensure_level(1);
        let l0 = std::mem::take(&mut self.levels[0]);
        let lo = l0
            .iter()
            .map(|t| t.min_key().to_string())
            .min()
            .expect("L0 not empty");
        let hi = l0
            .iter()
            .map(|t| t.max_key().to_string())
            .max()
            .expect("L0 not empty");
        let (overlap, keep): (Vec<SsTable>, Vec<SsTable>) = std::mem::take(&mut self.levels[1])
            .into_iter()
            .partition(|t| t.overlaps(&lo, &hi));
        let mut inputs = l0;
        inputs.extend(overlap);
        let outside: Vec<SsTable> = keep
            .iter()
            .cloned()
            .chain(self.levels[2..].iter().flatten().cloned())
            .collect();
        let merged = self.merge(&inputs, &outside);
        let mut level = keep;
        level.extend(self.split(&merged, table_bytes));
        level.sort_by(|a, b| a.min_key().cmp(b.min_key()));
        self.levels[1] = level;
    }

    /// Leveled: push one table of level `i` (round robin by key) down into
    /// the overlapping tables of level `i + 1`.
    fn leveled_level(&mut self, i: usize, table_bytes: usize) {
        self.ensure_level(i + 1);
        let pointer = self.pointers[i].clone();
        let at = self.levels[i]
            .iter()
            .position(|t| t.min_key() > pointer.as_str())
            .unwrap_or(0);
        let picked = self.levels[i].remove(at);
        self.pointers[i] = picked.max_key().to_string();
        let (overlap, keep): (Vec<SsTable>, Vec<SsTable>) = std::mem::take(&mut self.levels[i + 1])
            .into_iter()
            .partition(|t| t.overlaps(picked.min_key(), picked.max_key()));
        let mut inputs = vec![picked];
        inputs.extend(overlap);
        let outside: Vec<SsTable> = self
            .levels
            .iter()
            .enumerate()
            .filter(|(j, _)| *j != i + 1)
            .flat_map(|(_, l)| l.iter().cloned())
            .chain(keep.iter().cloned())
            .collect();
        let merged = self.merge(&inputs, &outside);
        let mut level = keep;
        level.extend(self.split(&merged, table_bytes));
        level.sort_by(|a, b| a.min_key().cmp(b.min_key()));
        self.levels[i + 1] = level;
    }

    fn ensure_level(&mut self, i: usize) {
        while self.levels.len() <= i {
            self.levels.push(Vec::new());
            self.pointers.push(String::new());
        }
    }

    /// Cut merged entries into tables of about `table_bytes` each.
    fn split(&mut self, merged: &[Entry], table_bytes: usize) -> Vec<SsTable> {
        let mut out = Vec::new();
        let mut start = 0;
        let mut bytes = 0;
        for (i, e) in merged.iter().enumerate() {
            bytes += e.encode().len();
            if bytes >= table_bytes || i + 1 == merged.len() {
                let t = self.build_table(&merged[start..=i]);
                self.stats.compaction_write_bytes += t.size_bytes() as u64;
                out.push(t);
                start = i + 1;
                bytes = 0;
            }
        }
        out
    }

    /// Merge `inputs`: the newest entry per key wins, and a tombstone is
    /// dropped once its grace period has passed, if no table in `outside`
    /// may hold an older value for the key.
    fn merge(&mut self, inputs: &[SsTable], outside: &[SsTable]) -> Vec<Entry> {
        self.stats.compactions += 1;
        let mut newest: BTreeMap<String, Entry> = BTreeMap::new();
        for t in inputs {
            self.stats.compaction_read_bytes += t.size_bytes() as u64;
            for e in t.entries() {
                if newest.get(&e.key).is_none_or(|o| e.seq > o.seq) {
                    newest.insert(e.key.clone(), e);
                }
            }
        }
        let now = self.now_ms;
        let grace = self.cfg.gc_grace_ms;
        let mut out = Vec::with_capacity(newest.len());
        for (k, e) in newest {
            let expired = e.is_tombstone() && now.saturating_sub(e.written_ms) >= grace;
            if expired && !outside.iter().any(|t| t.may_contain(&k)) {
                self.stats.tombstones_purged += 1;
                self.remember_counters(&e);
                continue;
            }
            out.push(e);
        }
        out
    }

    /// Flush, then merge every table into one sorted run (size-tiered: one
    /// table; leveled: the deepest level). Purges every tombstone past its
    /// grace period. What `nodetool compact` does.
    pub fn major_compact(&mut self) {
        self.flush();
        let all: Vec<SsTable> = self.levels.iter_mut().flat_map(std::mem::take).collect();
        if all.is_empty() {
            return;
        }
        let merged = self.merge(&all, &[]);
        match self.cfg.compaction {
            Compaction::SizeTiered { .. } => {
                if !merged.is_empty() {
                    let t = self.build_table(&merged);
                    self.stats.compaction_write_bytes += t.size_bytes() as u64;
                    self.levels[0].push(t);
                }
            }
            Compaction::Leveled { table_bytes, .. } => {
                let deepest = self.levels.len().max(2) - 1;
                self.ensure_level(deepest);
                let tables = self.split(&merged, table_bytes);
                self.levels[deepest] = tables;
            }
        }
    }

    /// Keep only the keys for which `keep` is true, rewriting every table
    /// that holds others (what `nodetool cleanup` does after a node joins
    /// and this node no longer replicates some ranges). Returns the number
    /// of keys dropped.
    pub fn retain(&mut self, mut keep: impl FnMut(&str) -> bool) -> usize {
        self.flush();
        let mut dropped = 0;
        for li in 0..self.levels.len() {
            let tables = std::mem::take(&mut self.levels[li]);
            let mut out = Vec::new();
            for t in tables {
                let entries = t.entries();
                let mut kept: Vec<Entry> = Vec::with_capacity(entries.len());
                for e in &entries {
                    if keep(&e.key) {
                        kept.push(e.clone());
                    } else {
                        self.remember_counters(e);
                    }
                }
                if kept.len() == entries.len() {
                    out.push(t);
                    continue;
                }
                dropped += entries.len() - kept.len();
                self.stats.compactions += 1;
                self.stats.compaction_read_bytes += t.size_bytes() as u64;
                if !kept.is_empty() {
                    let nt = self.build_table(&kept);
                    self.stats.compaction_write_bytes += nt.size_bytes() as u64;
                    out.push(nt);
                }
            }
            self.levels[li] = out;
        }
        dropped
    }

    /// The process dies: the memtable is lost, the WAL keeps its synced
    /// bytes and `keep_unsynced` more (see [`Wal::crash`]). Call
    /// [`Engine::recover`] on restart.
    pub fn crash(&mut self, keep_unsynced: usize) {
        self.memtable.clear();
        self.mem_bytes = 0;
        self.wal.crash(keep_unsynced);
    }

    /// The process dies while appending the WAL record for this write:
    /// only `persisted` bytes of it reach the disk.
    pub fn crash_during_put(&mut self, key: &str, versions: Vec<Versioned>, persisted: usize) {
        let e = Entry {
            key: key.to_string(),
            seq: self.next_seq,
            written_ms: self.now_ms,
            versions,
        };
        self.memtable.clear();
        self.mem_bytes = 0;
        self.wal.crash_during_append(&e, persisted);
    }

    /// Restart after a crash: replay the WAL into the memtable, stop at a
    /// torn or corrupt record and cut the log there.
    pub fn recover(&mut self) -> Recovery {
        let replay = self.wal.replay();
        self.wal.truncate(replay.valid_bytes);
        self.memtable.clear();
        self.mem_bytes = 0;
        let mut max_seq = self
            .levels
            .iter()
            .flatten()
            .map(SsTable::max_seq)
            .max()
            .unwrap_or(0);
        for e in replay.entries.iter().cloned() {
            max_seq = max_seq.max(e.seq);
            let len = e.encode().len();
            self.insert_memtable(e, len);
        }
        // The sequence counter lived in memory: rebuild it from the disk.
        self.next_seq = max_seq + 1;
        self.stats.recoveries += 1;
        self.stats.replayed_records += replay.entries.len() as u64;
        self.stats.wal_dropped_bytes += replay.dropped_bytes as u64;
        Recovery {
            replayed: replay.entries.len(),
            dropped_bytes: replay.dropped_bytes,
            damage: replay.damage,
        }
    }

    /// The WAL (for failure injection and inspection).
    pub fn wal_mut(&mut self) -> &mut Wal {
        &mut self.wal
    }

    /// The tables, by level (level 0 first; size-tiered uses only level 0).
    pub fn levels(&self) -> &[Vec<SsTable>] {
        &self.levels
    }

    /// Number of SSTables.
    pub fn table_count(&self) -> usize {
        self.levels.iter().map(Vec::len).sum()
    }

    /// Bytes in the memtable.
    pub fn memtable_bytes(&self) -> usize {
        self.mem_bytes
    }

    /// Bytes in the WAL.
    pub fn wal_bytes(&self) -> usize {
        self.wal.len()
    }

    /// Bytes of all SSTables.
    pub fn table_bytes(&self) -> usize {
        self.levels.iter().flatten().map(SsTable::size_bytes).sum()
    }

    /// Bytes of live data: the newest entry of every key that is not a
    /// tombstone, encoded.
    pub fn live_bytes(&self) -> usize {
        self.scan()
            .values()
            .filter(|e| !e.is_tombstone())
            .map(|e| e.encode().len())
            .sum()
    }

    /// SSTable bytes per byte of live data (flush first for a fair number).
    pub fn space_amplification(&self) -> f64 {
        ratio(self.table_bytes() as u64, self.live_bytes() as u64)
    }

    /// The counters, read counters included.
    pub fn stats(&self) -> EngineStats {
        EngineStats {
            gets: self.reads.gets.get(),
            tables_checked: self.reads.tables_checked.get(),
            blocks_read: self.reads.blocks_read.get(),
            false_positives: self.reads.false_positives.get(),
            ..self.stats.clone()
        }
    }

    /// Reset the read counters (to measure one phase of a benchmark).
    pub fn reset_read_stats(&self) {
        self.reads.gets.set(0);
        self.reads.tables_checked.set(0);
        self.reads.blocks_read.set(0);
        self.reads.false_positives.set(0);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::vclock::VClock;

    fn val(s: &str, n: u64) -> Vec<Versioned> {
        vec![Versioned::new(s, VClock::from_entries(&[("a", n)]))]
    }

    fn tomb(n: u64) -> Vec<Versioned> {
        vec![Versioned::tombstone(VClock::from_entries(&[("a", n)]))]
    }

    fn small(c: Compaction) -> EngineConfig {
        EngineConfig {
            memtable_bytes: 512,
            compaction: c,
            gc_grace_ms: 1_000,
            ..EngineConfig::default()
        }
    }

    const LEVELED: Compaction = Compaction::Leveled {
        l0_trigger: 4,
        base_bytes: 4_096,
        fanout: 4,
        table_bytes: 1_024,
    };

    #[test]
    fn reads_see_the_newest_write_across_flushes_and_compactions() {
        for c in [Compaction::SIZE_TIERED, LEVELED] {
            let mut e = Engine::new(small(c));
            for round in 1..=20u64 {
                for k in 0..30 {
                    e.put(&format!("k{k:02}"), val(&format!("r{round}"), round));
                }
            }
            assert!(e.stats().flushes > 10, "{}", c.name());
            assert!(e.stats().compactions > 0, "{}", c.name());
            for k in 0..30 {
                assert_eq!(
                    e.get(&format!("k{k:02}")),
                    Some(val("r20", 20)),
                    "{}",
                    c.name()
                );
            }
            assert_eq!(e.get("missing"), None);
            assert_eq!(e.keys().len(), 30);
            if let Compaction::Leveled { .. } = c {
                for level in &e.levels()[1..] {
                    assert!(
                        level.windows(2).all(|w| w[0].max_key() < w[1].min_key()),
                        "L1+ overlap"
                    );
                }
            }
        }
    }

    #[test]
    fn leveled_reads_less_and_writes_more_than_size_tiered() {
        let run = |c| {
            let mut e = Engine::new(small(c));
            for i in 0..3_000u64 {
                let k = (i * 7919) % 400;
                e.put(&format!("key-{k:04}"), val("0123456789abcdef", i));
            }
            e.flush();
            e.reset_read_stats();
            for k in 0..400 {
                assert!(e.get(&format!("key-{k:04}")).is_some());
            }
            (e.stats(), e.space_amplification())
        };
        let (st, st_space) = run(Compaction::SIZE_TIERED);
        let (lv, lv_space) = run(LEVELED);
        assert!(lv.table_write_amplification() > st.table_write_amplification());
        assert!(
            lv.read_amplification() <= st.read_amplification(),
            "{lv:?} {st:?}"
        );
        assert!(lv.tables_checked < st.tables_checked);
        assert!(lv_space < st_space, "{lv_space} vs {st_space}");
    }

    #[test]
    fn tombstones_are_purged_only_after_the_grace_period() {
        let mut e = Engine::new(small(Compaction::SIZE_TIERED));
        e.put("gone", val("x", 1));
        e.flush();
        e.put("gone", tomb(2));
        e.major_compact();
        assert_eq!(
            e.get("gone"),
            Some(tomb(2)),
            "inside the grace period: kept"
        );
        assert_eq!(e.stats().tombstones_purged, 0);
        e.set_now(1_000);
        e.major_compact();
        assert_eq!(e.get("gone"), None, "after the grace period: purged");
        assert_eq!(e.stats().tombstones_purged, 1);
    }

    #[test]
    fn an_expired_tombstone_is_kept_while_an_older_table_may_hold_the_value() {
        let mut e = Engine::new(small(Compaction::SIZE_TIERED));
        e.put("k", val("old", 1));
        e.flush(); // table 1 holds the live value
        e.put("k", tomb(2));
        e.set_now(5_000);
        e.flush(); // table 2 holds the tombstone
                   // Merge only the tombstone's table, with table 1 outside.
        let t2 = e.levels[0].pop().unwrap();
        let outside = e.levels[0].clone();
        let merged = e.merge(&[t2], &outside);
        assert_eq!(merged.len(), 1, "dropping it would bring 'old' back");
        assert_eq!(e.stats().tombstones_purged, 0);
    }

    #[test]
    fn crash_recovery_replays_the_wal_and_drops_a_torn_tail() {
        let mut e = Engine::new(EngineConfig {
            memtable_bytes: 1 << 20,
            ..EngineConfig::default()
        });
        for i in 1..=5 {
            e.put(&format!("k{i}"), val("v", i));
        }
        e.crash_during_put("k6", val("v", 6), 11);
        assert_eq!(e.get("k1"), None, "memtable lost");
        let r = e.recover();
        assert_eq!(
            (r.replayed, r.dropped_bytes, r.damage),
            (5, 11, Some(Damage::Torn))
        );
        assert_eq!(e.get("k5"), Some(val("v", 5)));
        assert_eq!(e.get("k6"), None);
        // New writes continue after the replayed sequence numbers.
        assert_eq!(e.put("k7", val("v", 7)), 6);
        assert_eq!(e.wal_mut().replay().damage, None, "the torn tail was cut");
    }

    #[test]
    fn group_commit_can_lose_acknowledged_writes() {
        let mut e = Engine::new(EngineConfig {
            memtable_bytes: 1 << 20,
            wal_sync_every: 8,
            ..EngineConfig::default()
        });
        for i in 1..=12 {
            e.put(&format!("k{i:02}"), val("v", i));
        }
        e.crash(0);
        assert_eq!(e.recover().replayed, 8);
        assert_eq!(e.keys().len(), 8);
    }

    #[test]
    fn retain_drops_keys_and_counts_the_rewrite() {
        let mut e = Engine::new(small(LEVELED));
        for i in 0..200u64 {
            e.put(&format!("k{i:03}"), val("v", i));
        }
        let dropped = e.retain(|k| k < "k100");
        assert_eq!(dropped, 100);
        assert_eq!(e.keys().len(), 100);
        assert!(e.get("k150").is_none() && e.get("k050").is_some());
    }
}
