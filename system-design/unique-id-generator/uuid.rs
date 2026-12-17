//! UUIDs version 4 and version 7 (RFC 9562).
//!
//! A UUID is 128 bits, written as 32 hex digits in groups of 8-4-4-4-12:
//!
//! ```text
//! v4: rrrrrrrr-rrrr-4rrr-Vrrr-rrrrrrrrrrrr   122 random bits
//! v7: tttttttt-tttt-7rrr-Vrrr-rrrrrrrrrrrr   48-bit Unix ms, then 74 random bits
//! ```
//!
//! The digit after the second hyphen is the version; `V` (8, 9, a or b)
//! marks the RFC variant (its two top bits are `10`).
//!
//! * **v4** needs no clock and no coordination: with 122 random bits, the
//!   chance of any collision among a billion UUIDs is about 1 in 10^19.
//!   Because they are random, inserting them into a B-tree index touches a
//!   random page every time, which hurts write-heavy databases.
//! * **v7** puts the Unix time in milliseconds first, so UUIDs created later
//!   sort later (to the millisecond) and new rows land at the right-hand end
//!   of an index, like auto-increment keys, while still needing no
//!   coordination. The time is visible to anyone who sees the ID.
//!
//! Author: Animesh Kumar Dubey

use crate::clock::Clock;
use crate::rng::Rng;
use std::fmt;
use std::sync::Arc;

/// A 128-bit UUID. Ordering compares the bytes, which for v7 is time order.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub struct Uuid([u8; 16]);

/// Why a string is not a UUID.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ParseUuidError {
    /// Not 36 characters.
    Length(usize),
    /// A hyphen is missing or misplaced.
    Hyphen(usize),
    /// A character that is not a hex digit.
    NotHex(usize),
}

impl fmt::Display for ParseUuidError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            ParseUuidError::Length(n) => write!(f, "a UUID has 36 characters, got {n}"),
            ParseUuidError::Hyphen(i) => write!(f, "expected '-' at position {i}"),
            ParseUuidError::NotHex(i) => write!(f, "not a hex digit at position {i}"),
        }
    }
}

impl std::error::Error for ParseUuidError {}

const HYPHENS: [usize; 4] = [8, 13, 18, 23];

impl Uuid {
    /// The nil UUID, all zeros.
    pub const NIL: Uuid = Uuid([0; 16]);

    /// A UUID from its 16 bytes, unchanged.
    pub fn from_bytes(bytes: [u8; 16]) -> Self {
        Uuid(bytes)
    }

    /// The 16 bytes, big-endian as written.
    pub fn as_bytes(&self) -> &[u8; 16] {
        &self.0
    }

    /// The UUID as one 128-bit number.
    pub fn as_u128(&self) -> u128 {
        u128::from_be_bytes(self.0)
    }

    /// Set the version nibble (byte 6, high half) and the RFC variant bits
    /// (byte 8, top two bits `10`). Everything else stays random.
    fn stamp(mut b: [u8; 16], version: u8) -> Self {
        b[6] = (b[6] & 0x0F) | (version << 4);
        b[8] = (b[8] & 0x3F) | 0x80;
        Uuid(b)
    }

    /// A version 4 UUID: 122 random bits.
    pub fn new_v4(rng: &mut dyn Rng) -> Self {
        let mut b = [0u8; 16];
        rng.fill_bytes(&mut b);
        Self::stamp(b, 4)
    }

    /// A version 7 UUID for `unix_ms`: the 48-bit big-endian millisecond
    /// timestamp in bytes 0..6, then random bits.
    pub fn new_v7(unix_ms: u64, rng: &mut dyn Rng) -> Self {
        let mut b = [0u8; 16];
        rng.fill_bytes(&mut b[6..]);
        // 48 bits of milliseconds last until the year 10889.
        b[..6].copy_from_slice(&(unix_ms & 0xFFFF_FFFF_FFFF).to_be_bytes()[2..]);
        Self::stamp(b, 7)
    }

    /// The version number (4 or 7 for UUIDs made here).
    pub fn version(&self) -> u8 {
        self.0[6] >> 4
    }

    /// Whether the variant bits are the RFC 9562 ones (`10`).
    pub fn is_rfc_variant(&self) -> bool {
        self.0[8] & 0xC0 == 0x80
    }

    /// The Unix millisecond timestamp of a version 7 UUID.
    pub fn timestamp_ms(&self) -> Option<u64> {
        if self.version() != 7 {
            return None;
        }
        let mut t = [0u8; 8];
        t[2..].copy_from_slice(&self.0[..6]);
        Some(u64::from_be_bytes(t))
    }

    /// Parse the 36-character hyphenated form, in either case.
    pub fn parse(s: &str) -> Result<Self, ParseUuidError> {
        let bytes = s.as_bytes();
        if bytes.len() != 36 {
            return Err(ParseUuidError::Length(bytes.len()));
        }
        let mut out = [0u8; 16];
        let mut nibble = 0;
        for (i, &c) in bytes.iter().enumerate() {
            if HYPHENS.contains(&i) {
                if c != b'-' {
                    return Err(ParseUuidError::Hyphen(i));
                }
                continue;
            }
            let v = (c as char).to_digit(16).ok_or(ParseUuidError::NotHex(i))? as u8;
            out[nibble / 2] |= if nibble % 2 == 0 { v << 4 } else { v };
            nibble += 1;
        }
        Ok(Uuid(out))
    }
}

impl fmt::Display for Uuid {
    /// Lower-case hex, 8-4-4-4-12, as RFC 9562 recommends for output.
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        for (i, b) in self.0.iter().enumerate() {
            if matches!(i, 4 | 6 | 8 | 10) {
                f.write_str("-")?;
            }
            write!(f, "{b:02x}")?;
        }
        Ok(())
    }
}

/// Makes version 7 UUIDs from an injected clock and random source.
///
/// RFC 9562 allows (but does not require) extra measures to keep UUIDs
/// monotonic inside one millisecond; this generator does not take them, so
/// two UUIDs from the same millisecond are in random order. See
/// [`crate::ulid::MonotonicUlid`] for the counter technique.
pub struct UuidV7Generator {
    clock: Arc<dyn Clock>,
    rng: Box<dyn Rng>,
}

impl UuidV7Generator {
    /// A generator reading time from `clock` and random bits from `rng`.
    pub fn new(clock: Arc<dyn Clock>, rng: Box<dyn Rng>) -> Self {
        UuidV7Generator { clock, rng }
    }

    /// The next UUID v7.
    // Named like Iterator::next on purpose; a generator is not an
    // iterator (it never ends, and ULID generation can fail).
    #[allow(clippy::should_implement_trait)]
    pub fn next(&mut self) -> Uuid {
        Uuid::new_v7(self.clock.now_ms(), self.rng.as_mut())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::clock::FakeClock;
    use crate::rng::SplitMix64;

    #[test]
    fn v4_has_version_and_variant() {
        let mut rng = SplitMix64::new(1);
        for _ in 0..100 {
            let u = Uuid::new_v4(&mut rng);
            let s = u.to_string();
            assert_eq!((u.version(), s.as_bytes()[14]), (4, b'4'));
            assert!(u.is_rfc_variant());
            assert!("89ab".contains(s.as_bytes()[19] as char), "{s}");
            assert_eq!(u.timestamp_ms(), None);
        }
    }

    #[test]
    fn v7_starts_with_the_timestamp_and_sorts_by_time() {
        let mut rng = SplitMix64::new(1);
        let ms = 0x0190_1234_5678; // 2024-ish
        let u = Uuid::new_v7(ms, &mut rng);
        assert!(u.to_string().starts_with("01901234-5678-7"));
        assert_eq!((u.version(), u.timestamp_ms()), (7, Some(ms)));
        assert!(u.is_rfc_variant());
        let later = Uuid::new_v7(ms + 1, &mut rng);
        assert!(later > u, "a later millisecond always sorts later");
    }

    #[test]
    fn display_parse_round_trip_and_case() {
        let mut rng = SplitMix64::new(9);
        let u = Uuid::new_v4(&mut rng);
        assert_eq!(Uuid::parse(&u.to_string()), Ok(u));
        assert_eq!(Uuid::parse(&u.to_string().to_uppercase()), Ok(u));
        assert_eq!(
            Uuid::NIL.to_string(),
            "00000000-0000-0000-0000-000000000000"
        );
        assert_eq!(Uuid::from_bytes(*u.as_bytes()), u);
        assert_eq!(
            Uuid::parse("00000000-0000-0000-0000-000000000001")
                .unwrap()
                .as_u128(),
            1
        );
    }

    #[test]
    fn parse_errors() {
        assert_eq!(Uuid::parse("abc"), Err(ParseUuidError::Length(3)));
        assert_eq!(
            Uuid::parse("00000000x0000-0000-0000-000000000000"),
            Err(ParseUuidError::Hyphen(8))
        );
        assert_eq!(
            Uuid::parse("0000000g-0000-0000-0000-000000000000"),
            Err(ParseUuidError::NotHex(7))
        );
        assert!(ParseUuidError::Length(1).to_string().contains("36"));
        assert!(
            !ParseUuidError::Hyphen(1).to_string().is_empty()
                && !ParseUuidError::NotHex(1).to_string().is_empty()
        );
    }

    #[test]
    fn generator_reads_the_injected_clock() {
        let clock = Arc::new(FakeClock::new(1_767_225_600_000));
        let mut g = UuidV7Generator::new(clock.clone(), Box::new(SplitMix64::new(3)));
        let a = g.next();
        clock.advance(1);
        let b = g.next();
        assert_eq!(b.timestamp_ms().unwrap() - a.timestamp_ms().unwrap(), 1);
        assert!(b > a);
    }
}
