//! The write-ahead log: every write is appended here *before* it changes
//! the memtable, so a crash loses at most what was not yet synced.
//!
//! The "disk" is a byte vector with a *synced* mark: bytes before the mark
//! have been fsynced and survive a crash; bytes after it are in the page
//! cache and may survive in part or not at all. That is enough to model
//! the three things a real log must handle:
//!
//! * **Group commit.** Syncing after every record is safest and slowest;
//!   syncing every `sync_every` records amortises the fsync but a crash can
//!   lose the last `sync_every - 1` acknowledged writes.
//! * **Torn writes.** Power fails in the middle of a record: the disk holds
//!   its first few bytes. Each record is framed as
//!   `u32 length | u32 CRC-32 of the payload | payload`, so replay sees a
//!   length that runs past the end, or a checksum that does not match, and
//!   stops there instead of applying garbage.
//! * **Corruption in the middle** (a flipped bit). Replay stops at the
//!   first bad record and reports how many bytes it dropped; nothing after
//!   a bad record can be trusted, because record boundaries are only known
//!   by reading the lengths in order.
//!
//! After the memtable is flushed to an SSTable the log is no longer needed
//! and is reset (a real engine starts a new segment file and deletes the
//! old one).
//!
//! Author: Animesh Kumar Dubey

use crate::codec::{Entry, Reader};

/// Bytes of framing per record (length + CRC).
pub const HEADER_BYTES: usize = 8;

const fn crc_table() -> [u32; 256] {
    let mut t = [0u32; 256];
    let mut i = 0;
    while i < 256 {
        let mut c = i as u32;
        let mut j = 0;
        while j < 8 {
            c = if c & 1 != 0 {
                0xEDB8_8320 ^ (c >> 1)
            } else {
                c >> 1
            };
            j += 1;
        }
        t[i] = c;
        i += 1;
    }
    t
}

static CRC_TABLE: [u32; 256] = crc_table();

/// CRC-32 (IEEE 802.3, the one in zlib and Ethernet).
pub fn crc32(bytes: &[u8]) -> u32 {
    let mut c = !0u32;
    for &b in bytes {
        c = CRC_TABLE[((c ^ b as u32) & 0xFF) as usize] ^ (c >> 8);
    }
    !c
}

/// Frame one entry as a log record.
pub fn frame(entry: &Entry) -> Vec<u8> {
    let payload = entry.encode();
    let mut out = Vec::with_capacity(HEADER_BYTES + payload.len());
    out.extend_from_slice(&(payload.len() as u32).to_le_bytes());
    out.extend_from_slice(&crc32(&payload).to_le_bytes());
    out.extend_from_slice(&payload);
    out
}

/// Why replay stopped before the end of the log.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Damage {
    /// The last record is cut short (a torn write).
    Torn,
    /// A complete record's checksum does not match (corruption).
    Checksum,
}

impl Damage {
    /// `"torn"` or `"checksum"`.
    pub fn name(self) -> &'static str {
        match self {
            Damage::Torn => "torn",
            Damage::Checksum => "checksum",
        }
    }
}

/// What replay read.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Replay {
    /// The good records, in order.
    pub entries: Vec<Entry>,
    /// Bytes holding good records.
    pub valid_bytes: usize,
    /// Bytes dropped after the last good record.
    pub dropped_bytes: usize,
    /// Why replay stopped early, if it did.
    pub damage: Option<Damage>,
}

/// An append-only log on a simulated disk.
#[derive(Debug, Clone)]
pub struct Wal {
    bytes: Vec<u8>,
    synced: usize,
    unsynced_records: usize,
    sync_every: usize,
    bytes_written: u64,
    syncs: u64,
}

impl Wal {
    /// An empty log that syncs every `sync_every` records (1 = every write).
    pub fn new(sync_every: usize) -> Self {
        Wal {
            bytes: Vec::new(),
            synced: 0,
            unsynced_records: 0,
            sync_every: sync_every.max(1),
            bytes_written: 0,
            syncs: 0,
        }
    }

    /// Append one record; returns its size in bytes. The record is synced
    /// when `sync_every` records are waiting.
    pub fn append(&mut self, entry: &Entry) -> usize {
        let rec = frame(entry);
        self.bytes.extend_from_slice(&rec);
        self.bytes_written += rec.len() as u64;
        self.unsynced_records += 1;
        if self.unsynced_records >= self.sync_every {
            self.sync();
        }
        rec.len()
    }

    /// fsync: everything appended so far survives a crash.
    pub fn sync(&mut self) {
        if self.synced < self.bytes.len() {
            self.syncs += 1;
        }
        self.synced = self.bytes.len();
        self.unsynced_records = 0;
    }

    /// Bytes in the log.
    pub fn len(&self) -> usize {
        self.bytes.len()
    }

    /// Whether the log is empty.
    pub fn is_empty(&self) -> bool {
        self.bytes.is_empty()
    }

    /// Bytes that would survive a crash now.
    pub fn synced_len(&self) -> usize {
        self.synced
    }

    /// Total bytes ever appended (for write amplification).
    pub fn bytes_written(&self) -> u64 {
        self.bytes_written
    }

    /// fsync calls made.
    pub fn syncs(&self) -> u64 {
        self.syncs
    }

    /// The process dies. Synced bytes survive; of the unsynced ones only
    /// the first `keep_unsynced` reach the disk (0 = none, which is the
    /// usual case; a value that cuts a record in two is a torn write).
    pub fn crash(&mut self, keep_unsynced: usize) {
        let end = self
            .synced
            .saturating_add(keep_unsynced)
            .min(self.bytes.len());
        self.bytes.truncate(end);
        self.synced = end;
        self.unsynced_records = 0;
    }

    /// The process dies while writing `entry`: only its first
    /// `persisted` bytes reach the disk. Earlier unsynced records are lost.
    pub fn crash_during_append(&mut self, entry: &Entry, persisted: usize) {
        self.crash(0);
        let rec = frame(entry);
        let n = persisted.min(rec.len());
        self.bytes.extend_from_slice(&rec[..n]);
        self.synced = self.bytes.len();
    }

    /// Flip one bit (failure injection: a bad sector or a bug).
    pub fn flip_bit(&mut self, offset: usize) {
        if let Some(b) = self.bytes.get_mut(offset) {
            *b ^= 0x10;
        }
    }

    /// Read every good record from the start, stopping at the first torn
    /// or corrupt one.
    pub fn replay(&self) -> Replay {
        let mut r = Reader::new(&self.bytes);
        let mut entries = Vec::new();
        let mut damage = None;
        let mut valid = 0;
        while r.remaining() > 0 {
            let (Some(len), Some(crc)) = (r.u32(), r.u32()) else {
                damage = Some(Damage::Torn);
                break;
            };
            let Some(payload) = r.take(len as usize) else {
                damage = Some(Damage::Torn);
                break;
            };
            if crc32(payload) != crc {
                damage = Some(Damage::Checksum);
                break;
            }
            match Entry::decode(&mut Reader::new(payload)) {
                Some(e) => entries.push(e),
                None => {
                    damage = Some(Damage::Checksum);
                    break;
                }
            }
            valid = r.pos();
        }
        Replay {
            entries,
            valid_bytes: valid,
            dropped_bytes: self.bytes.len() - valid,
            damage,
        }
    }

    /// Cut the log after `len` bytes (recovery drops a damaged tail so the
    /// next append does not follow garbage).
    pub fn truncate(&mut self, len: usize) {
        self.bytes.truncate(len);
        self.synced = self.synced.min(len);
    }

    /// Start a new, empty segment (after a memtable flush).
    pub fn reset(&mut self) {
        self.bytes.clear();
        self.synced = 0;
        self.unsynced_records = 0;
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::node::Versioned;
    use crate::vclock::VClock;

    fn entry(i: u64) -> Entry {
        Entry {
            key: format!("k{i}"),
            seq: i,
            written_ms: 0,
            versions: vec![Versioned::new(
                &format!("v{i}"),
                VClock::from_entries(&[("a", i)]),
            )],
        }
    }

    #[test]
    fn crc32_known_value() {
        assert_eq!(crc32(b"123456789"), 0xCBF4_3926);
        assert_eq!(crc32(b""), 0);
    }

    #[test]
    fn replay_returns_every_synced_record() {
        let mut w = Wal::new(1);
        for i in 1..=3 {
            w.append(&entry(i));
        }
        w.crash(0);
        let r = w.replay();
        assert_eq!(r.entries, vec![entry(1), entry(2), entry(3)]);
        assert_eq!((r.dropped_bytes, r.damage), (0, None));
        assert_eq!(w.syncs(), 3);
    }

    #[test]
    fn group_commit_loses_the_unsynced_records() {
        let mut w = Wal::new(4);
        for i in 1..=6 {
            w.append(&entry(i));
        }
        assert_eq!(w.syncs(), 1, "one fsync for the first four");
        w.crash(0);
        assert_eq!(w.replay().entries.len(), 4);
    }

    #[test]
    fn a_torn_last_record_is_detected_at_every_cut() {
        let full = frame(&entry(2)).len();
        for persisted in 1..full {
            let mut w = Wal::new(1);
            w.append(&entry(1));
            w.crash_during_append(&entry(2), persisted);
            let r = w.replay();
            assert_eq!(r.entries, vec![entry(1)], "cut at {persisted}");
            assert_eq!(r.dropped_bytes, persisted);
            // A cut inside the payload fails the length check; nothing is
            // ever applied from a partial record.
            assert_eq!(r.damage, Some(Damage::Torn));
        }
    }

    #[test]
    fn a_flipped_bit_stops_replay_at_that_record() {
        let mut w = Wal::new(1);
        for i in 1..=3 {
            w.append(&entry(i));
        }
        let first = frame(&entry(1)).len();
        w.flip_bit(first + HEADER_BYTES + 3); // inside record 2's payload
        let r = w.replay();
        assert_eq!(r.entries, vec![entry(1)]);
        assert_eq!(r.damage, Some(Damage::Checksum));
        w.truncate(r.valid_bytes);
        assert_eq!(w.replay().damage, None);
        w.reset();
        assert!(w.is_empty());
    }
}
