//! The byte format shared by the write-ahead log and the SSTables.
//!
//! Everything is little-endian and length-prefixed, so a reader always
//! knows how many bytes to expect and can tell a short (torn) buffer from a
//! complete one. One stored entry is:
//!
//! ```text
//! u32 key length | key bytes | u64 sequence | u64 written_ms |
//! u32 version count | per version: u8 tag (0 tombstone, 1 value)
//!                                  [u32 value length | value bytes]
//!                                  u32 clock length | clock text ("a:2,b:1")
//! ```
//!
//! The vector clock is kept in its text form: it is short, it is what the
//! HTTP API already uses, and it keeps a hex dump of a file readable.
//!
//! Author: Animesh Kumar Dubey

use crate::node::Versioned;
use crate::vclock::VClock;

/// One key's newest record: its sibling set plus the sequence number and
/// time of the write that produced it. A record whose versions are all
/// tombstones is a delete.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Entry {
    /// The key.
    pub key: String,
    /// Engine-wide write sequence (higher is newer).
    pub seq: u64,
    /// Virtual time of the write, for the tombstone grace period.
    pub written_ms: u64,
    /// The versions held for the key after the write.
    pub versions: Vec<Versioned>,
}

impl Entry {
    /// Whether every version is a tombstone (the key is deleted here).
    pub fn is_tombstone(&self) -> bool {
        self.versions.iter().all(|v| v.value.is_none())
    }

    /// The entry's encoded bytes.
    pub fn encode(&self) -> Vec<u8> {
        let mut out = Vec::with_capacity(64);
        self.encode_into(&mut out);
        out
    }

    /// Append the entry's bytes to `out`.
    pub fn encode_into(&self, out: &mut Vec<u8>) {
        put_bytes(out, self.key.as_bytes());
        out.extend_from_slice(&self.seq.to_le_bytes());
        out.extend_from_slice(&self.written_ms.to_le_bytes());
        out.extend_from_slice(&(self.versions.len() as u32).to_le_bytes());
        for v in &self.versions {
            match &v.value {
                Some(s) => {
                    out.push(1);
                    put_bytes(out, s.as_bytes());
                }
                None => out.push(0),
            }
            put_bytes(out, v.clock.to_string().as_bytes());
        }
    }

    /// Decode one entry from the front of `r`.
    pub fn decode(r: &mut Reader<'_>) -> Option<Entry> {
        let key = r.string()?;
        let seq = r.u64()?;
        let written_ms = r.u64()?;
        let n = r.u32()? as usize;
        let mut versions = Vec::with_capacity(n.min(64));
        for _ in 0..n {
            let value = match r.u8()? {
                0 => None,
                1 => Some(r.string()?),
                _ => return None,
            };
            let clock = VClock::parse(&r.string()?).ok()?;
            versions.push(Versioned { value, clock });
        }
        Some(Entry {
            key,
            seq,
            written_ms,
            versions,
        })
    }
}

/// Append a `u32` length and the bytes.
pub fn put_bytes(out: &mut Vec<u8>, b: &[u8]) {
    out.extend_from_slice(&(b.len() as u32).to_le_bytes());
    out.extend_from_slice(b);
}

/// A cursor over a byte slice. Every read returns `None` instead of
/// panicking when the buffer is too short, which is how a torn record is
/// noticed.
#[derive(Debug, Clone)]
pub struct Reader<'a> {
    buf: &'a [u8],
    pos: usize,
}

impl<'a> Reader<'a> {
    /// Read `buf` from the start.
    pub fn new(buf: &'a [u8]) -> Self {
        Reader { buf, pos: 0 }
    }

    /// Bytes consumed so far.
    pub fn pos(&self) -> usize {
        self.pos
    }

    /// Bytes left.
    pub fn remaining(&self) -> usize {
        self.buf.len() - self.pos
    }

    /// The next `n` bytes.
    pub fn take(&mut self, n: usize) -> Option<&'a [u8]> {
        if self.remaining() < n {
            return None;
        }
        let s = &self.buf[self.pos..self.pos + n];
        self.pos += n;
        Some(s)
    }

    /// One byte.
    pub fn u8(&mut self) -> Option<u8> {
        self.take(1).map(|b| b[0])
    }

    /// A little-endian `u32`.
    pub fn u32(&mut self) -> Option<u32> {
        self.take(4)
            .map(|b| u32::from_le_bytes(b.try_into().expect("4 bytes")))
    }

    /// A little-endian `u64`.
    pub fn u64(&mut self) -> Option<u64> {
        self.take(8)
            .map(|b| u64::from_le_bytes(b.try_into().expect("8 bytes")))
    }

    /// A length-prefixed UTF-8 string.
    pub fn string(&mut self) -> Option<String> {
        let n = self.u32()? as usize;
        String::from_utf8(self.take(n)?.to_vec()).ok()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn entry_round_trip_and_short_buffers() {
        let e = Entry {
            key: "cart:alice".into(),
            seq: 7,
            written_ms: 1_000,
            versions: vec![
                Versioned::new("milk", VClock::from_entries(&[("a", 2)])),
                Versioned::tombstone(VClock::from_entries(&[("b", 1)])),
            ],
        };
        let bytes = e.encode();
        assert_eq!(Entry::decode(&mut Reader::new(&bytes)), Some(e.clone()));
        assert!(!e.is_tombstone());
        for cut in 0..bytes.len() {
            assert_eq!(
                Entry::decode(&mut Reader::new(&bytes[..cut])),
                None,
                "cut {cut}"
            );
        }
        let t = Entry {
            versions: vec![Versioned::tombstone(VClock::new())],
            ..e
        };
        assert!(t.is_tombstone());
    }
}
