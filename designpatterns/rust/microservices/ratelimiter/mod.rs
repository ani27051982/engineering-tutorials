//! # Rate Limiter (token bucket per API key)
//!
//! The edge of a public API limits each client separately. Every API key has
//! its own bucket holding up to `capacity` tokens; a request takes one token,
//! and tokens flow back at `refill_per_second`. A full bucket allows a burst
//! of `capacity` requests; after that the client gets the steady rate.
//!
//! All maths is in integers. The bucket holds **milli-tokens** (1 token =
//! 1000), and `refill_per_second` tokens per second is exactly
//! `refill_per_second` milli-tokens per millisecond, so refilling needs no
//! division and never loses a fraction between requests.
//!
//! ```text
//! refill:  milli = min(capacity * 1000, milli + elapsed_ms * refill_per_second)
//! allow:   milli >= 1000  -> take 1000
//! reject:  retry_after_ms = ceil((1000 - milli) / refill_per_second)
//! ```
//!
//! Time comes from the same injected [`Clock`] as the circuit breaker lesson.
//! Behaviour matches `designpatterns/fixtures/regression/ratelimiter.json`.
//!
//! Author: Animesh Kumar Dubey

use std::collections::HashMap;
use std::fmt;

pub use crate::microservices::circuitbreaker::{Clock, ManualClock};

/// Milli-tokens per token.
const MILLI: u64 = 1000;

/// The largest capacity or refill rate whose milli-tokens still fit in a `u64`.
pub const MAX_LIMIT: u64 = u64::MAX / MILLI;

/// The answer to one request.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct RateLimitDecision {
    /// Whether the request may proceed.
    pub allowed: bool,
    /// 0 when allowed; otherwise how long until one token is there, rounded
    /// up so a client that waits exactly this long succeeds.
    pub retry_after_ms: u64,
    /// Whole tokens left after this request (0 when rejected).
    pub remaining: u64,
}

/// Invalid input to the limiter.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum RateLimitError {
    /// `capacity` or `refill_per_second` was 0.
    InvalidLimits,
    /// The API key was empty.
    EmptyKey,
}

impl fmt::Display for RateLimitError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            RateLimitError::InvalidLimits => {
                write!(
                    f,
                    "capacity and refill_per_second must be from 1 to {MAX_LIMIT}"
                )
            }
            RateLimitError::EmptyKey => write!(f, "empty api key"),
        }
    }
}

impl std::error::Error for RateLimitError {}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
struct Limits {
    capacity: u64,
    refill_per_second: u64,
}

impl Limits {
    fn new(capacity: u64, refill_per_second: u64) -> Result<Self, RateLimitError> {
        let valid = 1..=MAX_LIMIT;
        if !valid.contains(&capacity) || !valid.contains(&refill_per_second) {
            return Err(RateLimitError::InvalidLimits);
        }
        Ok(Limits {
            capacity,
            refill_per_second,
        })
    }
}

#[derive(Debug, Clone)]
struct Bucket {
    milli_tokens: u64,
    last_refill_ms: u64,
}

/// One token bucket per API key, with optional per-key limits.
///
/// ```
/// use designpatterns::microservices::ratelimiter::*;
/// let clock = ManualClock::new(0);
/// let mut limiter = RateLimiter::new(2, 1, clock.clone())?;
/// assert!(limiter.try_acquire("key-a")?.allowed);
/// assert!(limiter.try_acquire("key-a")?.allowed);
/// let rejected = limiter.try_acquire("key-a")?;
/// assert_eq!((rejected.allowed, rejected.retry_after_ms), (false, 1000));
/// assert!(limiter.try_acquire("key-b")?.allowed); // keys are independent
/// # Ok::<(), RateLimitError>(())
/// ```
#[derive(Debug, Clone)]
pub struct RateLimiter<C: Clock> {
    clock: C,
    defaults: Limits,
    overrides: HashMap<String, Limits>,
    buckets: HashMap<String, Bucket>,
}

impl<C: Clock> RateLimiter<C> {
    /// A limiter whose default bucket holds `capacity` tokens and refills
    /// `refill_per_second` tokens per second.
    ///
    /// # Errors
    /// [`RateLimitError::InvalidLimits`] if either is 0.
    pub fn new(capacity: u64, refill_per_second: u64, clock: C) -> Result<Self, RateLimitError> {
        Ok(RateLimiter {
            clock,
            defaults: Limits::new(capacity, refill_per_second)?,
            overrides: HashMap::new(),
            buckets: HashMap::new(),
        })
    }

    /// The `(capacity, refill_per_second)` that apply to `key`.
    pub fn limits_for(&self, key: &str) -> (u64, u64) {
        let l = self.limits(key);
        (l.capacity, l.refill_per_second)
    }

    fn limits(&self, key: &str) -> Limits {
        self.overrides.get(key).copied().unwrap_or(self.defaults)
    }

    /// The key's bucket, created full on first use and refilled up to now.
    fn refilled(&mut self, key: &str) -> &mut Bucket {
        let limits = self.limits(key);
        let now = self.clock.now_ms();
        let bucket = self.buckets.entry(key.to_string()).or_insert(Bucket {
            milli_tokens: limits.capacity * MILLI,
            last_refill_ms: now,
        });
        // A clock that went backwards adds nothing and does not move
        // last_refill back (which would refill the same interval twice).
        if now > bucket.last_refill_ms {
            let added = (now - bucket.last_refill_ms).saturating_mul(limits.refill_per_second);
            bucket.milli_tokens = bucket
                .milli_tokens
                .saturating_add(added)
                .min(limits.capacity * MILLI);
            bucket.last_refill_ms = now;
        }
        bucket
    }

    /// Takes one token from `key`'s bucket if it has one.
    ///
    /// # Errors
    /// [`RateLimitError::EmptyKey`] for an empty key.
    pub fn try_acquire(&mut self, key: &str) -> Result<RateLimitDecision, RateLimitError> {
        if key.is_empty() {
            return Err(RateLimitError::EmptyKey);
        }
        let rate = self.limits(key).refill_per_second;
        let bucket = self.refilled(key);
        if bucket.milli_tokens >= MILLI {
            bucket.milli_tokens -= MILLI;
            return Ok(RateLimitDecision {
                allowed: true,
                retry_after_ms: 0,
                remaining: bucket.milli_tokens / MILLI,
            });
        }
        // Round up: a floor would send the client back 1 ms too early.
        let deficit = MILLI - bucket.milli_tokens;
        Ok(RateLimitDecision {
            allowed: false,
            retry_after_ms: deficit.div_ceil(rate),
            remaining: 0,
        })
    }

    /// Gives `key` its own limits from now on. An existing bucket is first
    /// refilled up to now at the **old** rate, then clamped to the new
    /// capacity: an override never hands out free tokens.
    ///
    /// # Errors
    /// [`RateLimitError::EmptyKey`] or [`RateLimitError::InvalidLimits`].
    pub fn set_override(
        &mut self,
        key: &str,
        capacity: u64,
        refill_per_second: u64,
    ) -> Result<(), RateLimitError> {
        if key.is_empty() {
            return Err(RateLimitError::EmptyKey);
        }
        let limits = Limits::new(capacity, refill_per_second)?;
        if self.buckets.contains_key(key) {
            let bucket = self.refilled(key); // settle the old rate first
            bucket.milli_tokens = bucket.milli_tokens.min(capacity * MILLI);
        }
        self.overrides.insert(key.to_string(), limits);
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn limiter(capacity: u64, rate: u64) -> (ManualClock, RateLimiter<ManualClock>) {
        let clock = ManualClock::new(0);
        (
            clock.clone(),
            RateLimiter::new(capacity, rate, clock).unwrap(),
        )
    }

    #[test]
    fn burst_then_reject_with_retry_after() {
        let (clock, mut l) = limiter(3, 1);
        for remaining in [2, 1, 0] {
            assert_eq!(l.try_acquire("k").unwrap().remaining, remaining);
        }
        let d = l.try_acquire("k").unwrap();
        assert_eq!((d.allowed, d.retry_after_ms, d.remaining), (false, 1000, 0));
        clock.set(250);
        assert_eq!(l.try_acquire("k").unwrap().retry_after_ms, 750);
        clock.set(1000);
        assert!(l.try_acquire("k").unwrap().allowed);
    }

    #[test]
    fn keys_are_independent() {
        let (_, mut l) = limiter(1, 1);
        assert!(l.try_acquire("a").unwrap().allowed);
        assert!(!l.try_acquire("a").unwrap().allowed);
        assert!(l.try_acquire("b").unwrap().allowed);
    }

    #[test]
    fn refill_is_capped_at_capacity() {
        let (clock, mut l) = limiter(2, 10);
        l.try_acquire("k").unwrap();
        l.try_acquire("k").unwrap();
        clock.set(10_000);
        assert_eq!(l.try_acquire("k").unwrap().remaining, 1);
        assert_eq!(l.try_acquire("k").unwrap().remaining, 0);
        assert!(!l.try_acquire("k").unwrap().allowed);
    }

    #[test]
    fn retry_after_rounds_up() {
        let (_, mut l) = limiter(1, 3);
        l.try_acquire("k").unwrap();
        assert_eq!(l.try_acquire("k").unwrap().retry_after_ms, 334);
    }

    #[test]
    fn override_raises_a_new_key_and_clamps_an_existing_one() {
        let (clock, mut l) = limiter(2, 1);
        l.set_override("partner", 5, 5).unwrap();
        assert_eq!(l.try_acquire("partner").unwrap().remaining, 4);
        assert_eq!(l.limits_for("partner"), (5, 5));
        l.try_acquire("big").unwrap(); // 1 token left
        clock.set(1000); // old rate refills to 2
        l.set_override("big", 1, 1).unwrap();
        assert_eq!(l.try_acquire("big").unwrap().remaining, 0);
        assert!(!l.try_acquire("big").unwrap().allowed);
    }

    #[test]
    fn invalid_input_fails() {
        assert_eq!(
            RateLimiter::new(0, 1, ManualClock::new(0)).unwrap_err(),
            RateLimitError::InvalidLimits
        );
        assert_eq!(
            RateLimiter::new(1, 0, ManualClock::new(0)).unwrap_err(),
            RateLimitError::InvalidLimits
        );
        let (_, mut l) = limiter(1, 1);
        assert_eq!(l.try_acquire(""), Err(RateLimitError::EmptyKey));
        assert_eq!(l.set_override("", 1, 1), Err(RateLimitError::EmptyKey));
        assert_eq!(
            l.set_override("k", 0, 1),
            Err(RateLimitError::InvalidLimits)
        );
    }

    #[test]
    fn clock_going_backwards_adds_nothing() {
        let clock = ManualClock::new(10_000);
        let mut l = RateLimiter::new(1, 1, clock.clone()).unwrap();
        l.try_acquire("k").unwrap();
        clock.set(0);
        assert_eq!(l.try_acquire("k").unwrap().retry_after_ms, 1000);
        clock.set(11_000);
        assert!(l.try_acquire("k").unwrap().allowed);
    }
}
