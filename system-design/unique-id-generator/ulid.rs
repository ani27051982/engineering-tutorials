//! ULIDs: Universally Unique Lexicographically Sortable Identifiers.
//!
//! A ULID is 128 bits, like a UUID, but written as 26 characters of
//! Crockford's base32 so that *string* order is time order:
//!
//! ```text
//!  01KDVDNA00  Z9XW2M1A7HCB4EVN3R
//!  |--------|  |----------------|
//!  48-bit ms    80 random bits
//!  (10 chars)   (16 chars)
//! ```
//!
//! Crockford's alphabet `0123456789ABCDEFGHJKMNPQRSTVWXYZ` leaves out I, L,
//! O and U so IDs read aloud or typed by hand are not confused (decoding
//! accepts i/l as 1 and o as 0), and it is in ASCII order, so comparing two
//! ULID strings compares their numbers. 26 x 5 = 130 bits carry 128, so the
//! first character is at most `7`.
//!
//! **Monotonic mode** (from the ULID spec): inside one millisecond the
//! generator does not draw new random bits; it adds 1 to the previous
//! random part. IDs from one generator are then strictly increasing even at
//! thousands per millisecond. If the clock goes backwards the previous
//! timestamp is kept and the counting continues, which preserves order at
//! the price of a timestamp that is briefly ahead of the clock (contrast
//! with Snowflake, which refuses). Overflowing the 80-bit random part inside
//! one millisecond is an error.
//!
//! Author: Animesh Kumar Dubey

use crate::clock::Clock;
use crate::rng::Rng;
use std::fmt;
use std::sync::Arc;

/// Crockford's base32 alphabet.
pub const ALPHABET: &[u8; 32] = b"0123456789ABCDEFGHJKMNPQRSTVWXYZ";

const RANDOM_BITS: u32 = 80;
const RANDOM_MASK: u128 = (1 << RANDOM_BITS) - 1;
/// Largest timestamp a ULID can hold (2^48 - 1 ms).
pub const MAX_TIMESTAMP: u64 = (1 << 48) - 1;

/// A 128-bit ULID.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub struct Ulid(u128);

/// Errors from parsing or generating ULIDs.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum UlidError {
    /// Not 26 characters.
    Length(usize),
    /// A character outside Crockford's base32.
    InvalidChar(usize),
    /// The first character is above `7`: the value needs more than 128 bits.
    Overflow,
    /// More than 2^80 ULIDs in one millisecond (monotonic mode).
    RandomOverflow,
    /// The timestamp does not fit in 48 bits.
    TimestampTooLarge,
}

impl fmt::Display for UlidError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            UlidError::Length(n) => write!(f, "a ULID has 26 characters, got {n}"),
            UlidError::InvalidChar(i) => write!(f, "invalid base32 character at position {i}"),
            UlidError::Overflow => write!(f, "value exceeds 128 bits (first character above 7)"),
            UlidError::RandomOverflow => write!(f, "random part exhausted within one millisecond"),
            UlidError::TimestampTooLarge => write!(f, "timestamp exceeds 48 bits"),
        }
    }
}

impl std::error::Error for UlidError {}

impl Ulid {
    /// A ULID from a timestamp and an 80-bit random part (extra bits are
    /// masked off).
    pub fn from_parts(unix_ms: u64, random: u128) -> Result<Self, UlidError> {
        if unix_ms > MAX_TIMESTAMP {
            return Err(UlidError::TimestampTooLarge);
        }
        Ok(Ulid(
            (unix_ms as u128) << RANDOM_BITS | (random & RANDOM_MASK),
        ))
    }

    /// A ULID with fresh random bits.
    pub fn new(unix_ms: u64, rng: &mut dyn Rng) -> Result<Self, UlidError> {
        let random = (rng.next_u64() as u128) << 64 | rng.next_u64() as u128;
        Self::from_parts(unix_ms, random)
    }

    /// The Unix millisecond timestamp.
    pub fn timestamp_ms(&self) -> u64 {
        (self.0 >> RANDOM_BITS) as u64
    }

    /// The 80-bit random part.
    pub fn random(&self) -> u128 {
        self.0 & RANDOM_MASK
    }

    /// The ULID as a number.
    pub fn as_u128(&self) -> u128 {
        self.0
    }

    /// Parse 26 characters of Crockford base32 (any case; I/L read as 1 and
    /// O as 0, as Crockford specifies).
    pub fn parse(s: &str) -> Result<Self, UlidError> {
        let b = s.as_bytes();
        if b.len() != 26 {
            return Err(UlidError::Length(b.len()));
        }
        let mut v: u128 = 0;
        for (i, &c) in b.iter().enumerate() {
            let d = decode_char(c).ok_or(UlidError::InvalidChar(i))?;
            if i == 0 && d > 7 {
                return Err(UlidError::Overflow);
            }
            v = v << 5 | d as u128;
        }
        Ok(Ulid(v))
    }
}

fn decode_char(c: u8) -> Option<u8> {
    let c = c.to_ascii_uppercase();
    match c {
        b'I' | b'L' => Some(1),
        b'O' => Some(0),
        _ => ALPHABET.iter().position(|&a| a == c).map(|p| p as u8),
    }
}

impl fmt::Display for Ulid {
    /// 26 upper-case Crockford base32 characters, most significant first.
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        let mut out = [0u8; 26];
        for (i, slot) in out.iter_mut().enumerate() {
            let shift = 5 * (25 - i);
            *slot = ALPHABET[((self.0 >> shift) & 0x1F) as usize];
        }
        f.write_str(std::str::from_utf8(&out).expect("alphabet is ASCII"))
    }
}

/// A ULID generator in monotonic mode.
pub struct MonotonicUlid {
    clock: Arc<dyn Clock>,
    rng: Box<dyn Rng>,
    last: Option<Ulid>,
}

impl MonotonicUlid {
    /// A generator reading time from `clock` and random bits from `rng`.
    pub fn new(clock: Arc<dyn Clock>, rng: Box<dyn Rng>) -> Self {
        MonotonicUlid {
            clock,
            rng,
            last: None,
        }
    }

    /// The next ULID, strictly greater than every earlier one from this
    /// generator.
    // Named like Iterator::next on purpose; a generator is not an
    // iterator (it never ends, and ULID generation can fail).
    #[allow(clippy::should_implement_trait)]
    pub fn next(&mut self) -> Result<Ulid, UlidError> {
        let now = self.clock.now_ms();
        let id = match self.last {
            // Same millisecond, or the clock went backwards: keep the last
            // timestamp and add one to the random part.
            Some(last) if now <= last.timestamp_ms() => {
                if last.random() == RANDOM_MASK {
                    return Err(UlidError::RandomOverflow);
                }
                Ulid(last.0 + 1)
            }
            _ => Ulid::new(now, self.rng.as_mut())?,
        };
        self.last = Some(id);
        Ok(id)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::clock::FakeClock;
    use crate::rng::SplitMix64;

    const MS: u64 = 1_767_225_600_000;

    #[test]
    fn encoding_of_known_values() {
        assert_eq!(Ulid(0).to_string(), "00000000000000000000000000");
        assert_eq!(Ulid(u128::MAX).to_string(), "7ZZZZZZZZZZZZZZZZZZZZZZZZZ");
        assert_eq!(Ulid(31).to_string(), "0000000000000000000000000Z");
        // The timestamp takes the first 10 characters.
        let u = Ulid::from_parts(MS, 0).unwrap();
        assert!(u.to_string().ends_with("0000000000000000"));
        assert_eq!(&u.to_string()[..10], "01KDVDNA00");
    }

    #[test]
    fn parse_round_trip_and_crockford_aliases() {
        let mut rng = SplitMix64::new(5);
        let u = Ulid::new(MS, &mut rng).unwrap();
        assert_eq!(Ulid::parse(&u.to_string()), Ok(u));
        assert_eq!(Ulid::parse(&u.to_string().to_lowercase()), Ok(u));
        assert_eq!(Ulid::parse("0000000000000000000000000O"), Ok(Ulid(0)));
        assert_eq!(Ulid::parse("0000000000000000000000000i"), Ok(Ulid(1)));
        assert_eq!(Ulid::parse("0000000000000000000000000L"), Ok(Ulid(1)));
    }

    #[test]
    fn parse_errors() {
        assert_eq!(Ulid::parse("short"), Err(UlidError::Length(5)));
        assert_eq!(
            Ulid::parse("0000000000000000000000000U"),
            Err(UlidError::InvalidChar(25))
        );
        assert_eq!(
            Ulid::parse("80000000000000000000000000"),
            Err(UlidError::Overflow)
        );
        assert_eq!(
            Ulid::from_parts(MAX_TIMESTAMP + 1, 0),
            Err(UlidError::TimestampTooLarge)
        );
        for e in [
            UlidError::Length(1),
            UlidError::InvalidChar(1),
            UlidError::Overflow,
            UlidError::RandomOverflow,
            UlidError::TimestampTooLarge,
        ] {
            assert!(!e.to_string().is_empty());
        }
    }

    #[test]
    fn string_order_is_numeric_order() {
        let mut rng = SplitMix64::new(11);
        let mut ids: Vec<Ulid> = (0..200)
            .map(|i| Ulid::new(MS + i % 7, &mut rng).unwrap())
            .collect();
        let mut strings: Vec<String> = ids.iter().map(|u| u.to_string()).collect();
        ids.sort();
        strings.sort();
        assert_eq!(
            ids.iter().map(|u| u.to_string()).collect::<Vec<_>>(),
            strings
        );
    }

    #[test]
    fn monotonic_within_a_millisecond_and_across_clock_steps() {
        let clock = Arc::new(FakeClock::new(MS));
        let mut g = MonotonicUlid::new(clock.clone(), Box::new(SplitMix64::new(1)));
        let a = g.next().unwrap();
        let b = g.next().unwrap();
        assert_eq!(b.as_u128(), a.as_u128() + 1);
        clock.rewind(10);
        let c = g.next().unwrap();
        assert_eq!((c.timestamp_ms(), c.as_u128()), (MS, b.as_u128() + 1));
        clock.set(MS + 1);
        let d = g.next().unwrap();
        assert_eq!(d.timestamp_ms(), MS + 1);
        assert!(d > c);
    }

    #[test]
    fn random_overflow_is_an_error() {
        let clock = Arc::new(FakeClock::new(MS));
        let mut g = MonotonicUlid::new(clock, Box::new(SplitMix64::new(1)));
        g.last = Some(Ulid::from_parts(MS, RANDOM_MASK).unwrap());
        assert_eq!(g.next(), Err(UlidError::RandomOverflow));
    }
}
