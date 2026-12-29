//! Injected randomness.
//!
//! UUID v4, UUID v7 and ULID need random bits. Generators take a `&mut dyn
//! Rng` so tests can use a seeded [`SplitMix64`] and get the same IDs on
//! every run.
//!
//! **Security note.** SplitMix64 is fast and statistically good but it is
//! *not* cryptographically secure: anyone who sees a few outputs can predict
//! the rest. It also has only 64 bits of state: two generators whose seeds
//! happen to lie on the same stretch of its one cycle repeat each other's
//! output, so UUIDs made from it are far from the 122 random bits a v4 UUID
//! promises. It is for tests and simulations. The `idserver` binary uses
//! [`OsRng`], the operating system's random source, and so should anything
//! real (the `getrandom` crate does the same on every platform).
//!
//! Author: Animesh Kumar Dubey

use std::collections::hash_map::RandomState;
use std::fs::File;
use std::hash::{BuildHasher, Hasher};
use std::io::{self, BufReader, Read};
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{SystemTime, UNIX_EPOCH};

/// A source of uniformly random 64-bit words.
pub trait Rng: Send {
    /// The next 64 random bits.
    fn next_u64(&mut self) -> u64;

    /// Fill `buf` with random bytes (big-endian words, so the byte order
    /// does not depend on the machine).
    fn fill_bytes(&mut self, buf: &mut [u8]) {
        for chunk in buf.chunks_mut(8) {
            let word = self.next_u64().to_be_bytes();
            chunk.copy_from_slice(&word[..chunk.len()]);
        }
    }
}

/// SplitMix64 (Steele, Lea and Flood, 2014): a 64-bit counter run through a
/// strong mixing function. One `u64` of state, every seed is valid.
#[derive(Debug, Clone)]
pub struct SplitMix64 {
    state: u64,
}

impl SplitMix64 {
    /// A generator that always produces the same sequence for `seed`.
    pub fn new(seed: u64) -> Self {
        SplitMix64 { state: seed }
    }

    /// A generator seeded from the process's hash-map randomness, the time
    /// and a counter, for a demo that wants other values on every run. Not
    /// for real IDs: see the module's security note.
    pub fn from_entropy() -> Self {
        static COUNTER: AtomicU64 = AtomicU64::new(0);
        let mut h = RandomState::new().build_hasher();
        h.write_u64(COUNTER.fetch_add(1, Ordering::Relaxed));
        let nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_nanos())
            .unwrap_or(0);
        h.write_u128(nanos);
        SplitMix64::new(h.finish())
    }
}

/// The operating system's cryptographic random source, `/dev/urandom`
/// (Linux, macOS and the BSDs), read 4 KiB at a time.
#[derive(Debug)]
pub struct OsRng(BufReader<File>);

impl OsRng {
    /// Open the source.
    pub fn open() -> io::Result<Self> {
        Ok(OsRng(BufReader::with_capacity(
            4096,
            File::open("/dev/urandom")?,
        )))
    }
}

impl Rng for OsRng {
    fn next_u64(&mut self) -> u64 {
        let mut word = [0; 8];
        // Does not fail once it is open. If it ever did, no ID (the server
        // answers 500) is better than one from a weaker source.
        self.0.read_exact(&mut word).expect("read /dev/urandom");
        u64::from_be_bytes(word)
    }
}

impl Rng for SplitMix64 {
    fn next_u64(&mut self) -> u64 {
        self.state = self.state.wrapping_add(0x9E37_79B9_7F4A_7C15);
        let mut z = self.state;
        z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
        z ^ (z >> 31)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn same_seed_same_sequence() {
        let (mut a, mut b) = (SplitMix64::new(7), SplitMix64::new(7));
        for _ in 0..100 {
            assert_eq!(a.next_u64(), b.next_u64());
        }
        assert_ne!(SplitMix64::new(1).next_u64(), SplitMix64::new(2).next_u64());
    }

    #[test]
    fn known_first_output_for_seed_zero() {
        // The reference value from the SplitMix64 paper's C code.
        assert_eq!(SplitMix64::new(0).next_u64(), 0xE220_A839_7B1D_CDAF);
    }

    #[test]
    fn fill_bytes_handles_partial_words() {
        let mut r = SplitMix64::new(0);
        let mut buf = [0u8; 11];
        r.fill_bytes(&mut buf);
        assert_eq!(&buf[..8], &0xE220_A839_7B1D_CDAFu64.to_be_bytes());
        assert_ne!(&buf[8..], &[0, 0, 0]);
    }

    #[test]
    fn the_system_source_gives_distinct_words() {
        let (mut a, mut b) = (OsRng::open().unwrap(), OsRng::open().unwrap());
        let words: std::collections::HashSet<u64> = (0..1_000)
            .flat_map(|_| [a.next_u64(), b.next_u64()])
            .collect();
        assert_eq!(words.len(), 2_000); // by chance: 1 in 10^13
    }

    #[test]
    fn entropy_seeds_differ() {
        assert_ne!(
            SplitMix64::from_entropy().next_u64(),
            SplitMix64::from_entropy().next_u64()
        );
    }
}
