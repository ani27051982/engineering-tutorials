//! Injected time.
//!
//! Every generator asks a [`Clock`] for the time instead of calling
//! `SystemTime::now()` itself. Tests drive a [`FakeClock`] by hand: they can
//! keep it on one millisecond to overflow a sequence, or move it backwards
//! to simulate an NTP correction, without sleeping.
//!
//! Author: Animesh Kumar Dubey

use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

/// A source of wall-clock time in milliseconds since the Unix epoch.
pub trait Clock: Send + Sync {
    /// Milliseconds since 1970-01-01T00:00:00Z.
    fn now_ms(&self) -> u64;
    /// Wait about `ms` milliseconds. A fake clock advances instead.
    fn sleep_ms(&self, ms: u64);
}

/// The real clock.
#[derive(Debug, Default, Clone, Copy)]
pub struct SystemClock;

impl Clock for SystemClock {
    fn now_ms(&self) -> u64 {
        // A system clock set before 1970 is a broken machine; report 0 and
        // let the generators refuse (Snowflake: before its epoch).
        SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_millis() as u64)
            .unwrap_or(0)
    }

    fn sleep_ms(&self, ms: u64) {
        std::thread::sleep(Duration::from_millis(ms));
    }
}

/// A clock moved by hand. `sleep_ms` advances it, so a generator that waits
/// for the next millisecond finishes instantly and the wait is visible.
///
/// It is shared through an `Arc` and uses an atomic, so a test can move it
/// while a server thread reads it.
#[derive(Debug)]
pub struct FakeClock {
    now: AtomicU64,
    slept: AtomicU64,
}

impl FakeClock {
    /// A clock showing `ms` milliseconds since the Unix epoch.
    pub fn new(ms: u64) -> Self {
        FakeClock {
            now: AtomicU64::new(ms),
            slept: AtomicU64::new(0),
        }
    }

    /// Set the time (it may go backwards).
    pub fn set(&self, ms: u64) {
        self.now.store(ms, Ordering::SeqCst);
    }

    /// Move the time forward by `ms`.
    pub fn advance(&self, ms: u64) {
        self.now.fetch_add(ms, Ordering::SeqCst);
    }

    /// Move the time backwards by `ms` (an NTP step, a VM migration).
    pub fn rewind(&self, ms: u64) {
        self.now.fetch_sub(ms, Ordering::SeqCst);
    }

    /// Total milliseconds callers have slept on this clock.
    pub fn slept_ms(&self) -> u64 {
        self.slept.load(Ordering::SeqCst)
    }
}

impl Clock for FakeClock {
    fn now_ms(&self) -> u64 {
        self.now.load(Ordering::SeqCst)
    }

    fn sleep_ms(&self, ms: u64) {
        self.slept.fetch_add(ms, Ordering::SeqCst);
        self.advance(ms);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fake_clock_moves_only_when_told() {
        let c = FakeClock::new(1_000);
        assert_eq!(c.now_ms(), 1_000);
        c.advance(5);
        c.rewind(2);
        assert_eq!(c.now_ms(), 1_003);
        c.sleep_ms(7);
        assert_eq!((c.now_ms(), c.slept_ms()), (1_010, 7));
        c.set(42);
        assert_eq!(c.now_ms(), 42);
    }

    #[test]
    fn system_clock_is_after_2020() {
        assert!(SystemClock.now_ms() > 1_577_836_800_000);
        SystemClock.sleep_ms(0);
    }
}
